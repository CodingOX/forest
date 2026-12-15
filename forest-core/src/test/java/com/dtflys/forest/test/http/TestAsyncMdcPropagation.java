package com.dtflys.forest.test.http;

import com.dtflys.forest.backend.AsyncCallerRunsPolicy;
import com.dtflys.forest.backend.KotlinCoroutineHttpExecutor;
import com.dtflys.forest.backend.httpclient.HttpclientBackend;
import com.dtflys.forest.backend.okhttp3.OkHttp3Backend;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.converter.json.ForestJacksonConverter;
import com.dtflys.forest.http.ForestAsyncMode;
import com.dtflys.forest.http.ForestFuture;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.http.ForestURL;
import com.dtflys.forest.logging.DefaultLogHandler;
import com.dtflys.forest.logging.ForestJDKLogger;
import com.dtflys.forest.logging.ForestLogger;
import com.dtflys.forest.logging.MdcContextUtils;
import com.dtflys.forest.logging.RequestLogMessage;
import com.dtflys.forest.utils.ForestDataType;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.slf4j.MDC;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.nio.charset.Charset;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #4 回归测试：异步请求 SLF4J MDC 上下文透传、单线程复用防串号、CallerRunsPolicy 保护与无 SLF4J 降级
 */
@RunWith(Parameterized.class)
public class TestAsyncMdcPropagation {

    @Parameterized.Parameters(name = "backend={0}")
    public static Collection<Object[]> backends() {
        return Arrays.asList(new Object[][]{
                {HttpclientBackend.NAME},
                {OkHttp3Backend.NAME}
        });
    }

    private final String backendName;

    @Rule
    public MockWebServer server = new MockWebServer();

    public TestAsyncMdcPropagation(String backendName) {
        this.backendName = backendName;
    }

    @After
    public void tearDown() {
        MDC.clear();
    }

    private ForestConfiguration createSingleThreadAsyncConfig() {
        ForestConfiguration config = ForestConfiguration.createConfiguration();
        config.setBackendName(backendName);
        config.setCacheEnabled(false);
        config.setRetryCount(0);
        config.setMaxAsyncThreadSize(1);
        config.setMaxAsyncQueueSize(16);
        return config;
    }

    @Test
    public void testAsyncPlatformMdcPropagationAndSingleThreadNoLeakage() throws Exception {
        ForestConfiguration config = createSingleThreadAsyncConfig();

        AtomicReference<String> logTraceId = new AtomicReference<>();
        AtomicReference<String> callbackTraceId = new AtomicReference<>();
        AtomicReference<String> callbackUserId = new AtomicReference<>();
        AtomicReference<String> worker1Name = new AtomicReference<>();

        config.setLogHandler(new DefaultLogHandler() {
            @Override
            public void logRequest(RequestLogMessage requestLogMessage) {
                logTraceId.set(MDC.get("traceId"));
                super.logRequest(requestLogMessage);
            }
        });

        // 第 1 次请求：携带 MDC traceId=trace-A, userId=u-100
        server.enqueue(new MockResponse().setResponseCode(200).setBody("ok-1"));
        MDC.put("traceId", "trace-A");
        MDC.put("userId", "u-100");
        CountDownLatch latch1 = new CountDownLatch(1);
        ForestFuture<String> f1 = config.get("http://localhost:" + server.getPort() + "/mdc-1")
                .async()
                .onSuccess((data, req, res) -> {
                    worker1Name.set(Thread.currentThread().getName());
                    callbackTraceId.set(MDC.get("traceId"));
                    callbackUserId.set(MDC.get("userId"));
                    // 故意在回调内写入额外 MDC，验证 finally 会彻底清理不污染下一次复用
                    MDC.put("tempKey", "must-be-cleared");
                    latch1.countDown();
                })
                .execute(ForestFuture.class);
        f1.await(5, TimeUnit.SECONDS);
        assertThat(latch1.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(worker1Name.get()).isNotEqualTo(Thread.currentThread().getName());
        assertThat(logTraceId.get()).isEqualTo("trace-A");
        assertThat(callbackTraceId.get()).isEqualTo("trace-A");
        assertThat(callbackUserId.get()).isEqualTo("u-100");

        // 第 2 次请求：清空调用线程 MDC，在同一个单线程工作池中复用线程，绝不能串到 trace-A 或 tempKey
        server.enqueue(new MockResponse().setResponseCode(200).setBody("ok-2"));
        MDC.clear();
        logTraceId.set("UNSET");
        AtomicReference<String> worker2Name = new AtomicReference<>();
        AtomicReference<String> callback2TraceId = new AtomicReference<>("UNSET");
        AtomicReference<String> callback2TempKey = new AtomicReference<>("UNSET");
        CountDownLatch latch2 = new CountDownLatch(1);
        ForestFuture<String> f2 = config.get("http://localhost:" + server.getPort() + "/mdc-2")
                .async()
                .onSuccess((data, req, res) -> {
                    worker2Name.set(Thread.currentThread().getName());
                    callback2TraceId.set(MDC.get("traceId"));
                    callback2TempKey.set(MDC.get("tempKey"));
                    latch2.countDown();
                })
                .execute(ForestFuture.class);
        f2.await(5, TimeUnit.SECONDS);
        assertThat(latch2.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(worker2Name.get()).isEqualTo(worker1Name.get());
        assertThat(logTraceId.get()).isNull();
        assertThat(callback2TraceId.get()).isNull();
        assertThat(callback2TempKey.get()).isNull();

        // 第 3 次请求：500 错误路径仍能透传 trace-B，并在异常结束后清理
        server.enqueue(new MockResponse().setResponseCode(500).setBody("err"));
        MDC.put("traceId", "trace-B");
        AtomicReference<String> errorTraceId = new AtomicReference<>();
        CountDownLatch latch3 = new CountDownLatch(1);
        ForestFuture<String> f3 = config.get("http://localhost:" + server.getPort() + "/mdc-err")
                .async()
                .onError((ex, req, res) -> {
                    errorTraceId.set(MDC.get("traceId"));
                    latch3.countDown();
                })
                .execute(ForestFuture.class);
        f3.await(5, TimeUnit.SECONDS);
        assertThat(latch3.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(errorTraceId.get()).isEqualTo("trace-B");

        // 第 4 次请求：验证第 3 次错误路径结束后，工作线程 MDC 已清空
        server.enqueue(new MockResponse().setResponseCode(200).setBody("ok-4"));
        MDC.clear();
        AtomicReference<String> afterErrTraceId = new AtomicReference<>("UNSET");
        CountDownLatch latch4 = new CountDownLatch(1);
        ForestFuture<String> f4 = config.get("http://localhost:" + server.getPort() + "/mdc-after-err")
                .async()
                .onSuccess((data, req, res) -> {
                    afterErrTraceId.set(MDC.get("traceId"));
                    latch4.countDown();
                })
                .execute(ForestFuture.class);
        f4.await(5, TimeUnit.SECONDS);
        assertThat(latch4.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(afterErrTraceId.get()).isNull();
    }

    @Test
    public void testCallerRunsPolicyPreservesCallerMdc() throws Exception {
        ForestConfiguration config = ForestConfiguration.createConfiguration();
        config.setBackendName(backendName);
        config.setCacheEnabled(false);
        config.setRetryCount(0);
        config.setMaxAsyncThreadSize(1);
        config.setMaxAsyncQueueSize(0);
        config.setAsyncRejectPolicyClass(AsyncCallerRunsPolicy.class);

        // 占满唯一工作线程：用 Latch 确保第 1 个任务已进入工作线程并阻塞在服务端，
        // 从而 100% 确定性地迫使第 2 个请求通过 AsyncCallerRunsPolicy 在当前调用线程同步执行
        CountDownLatch workerEntered = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        server.setDispatcher(new okhttp3.mockwebserver.Dispatcher() {
            @Override
            public okhttp3.mockwebserver.MockResponse dispatch(okhttp3.mockwebserver.RecordedRequest request) throws InterruptedException {
                if ("/slow".equals(request.getPath())) {
                    workerEntered.countDown();
                    releaseWorker.await(5, TimeUnit.SECONDS);
                    return new MockResponse().setResponseCode(200).setBody("slow");
                }
                return new MockResponse().setResponseCode(200).setBody("caller-runs");
            }
        });

        String callerThreadName = Thread.currentThread().getName();
        MDC.put("traceId", "caller-slow");
        ForestFuture<String> slowFuture = config.get("http://localhost:" + server.getPort() + "/slow")
                .async()
                .execute(ForestFuture.class);

        assertThat(workerEntered.await(5, TimeUnit.SECONDS)).isTrue();

        MDC.put("traceId", "caller-preserved");
        MDC.put("tenant", "t-1");
        AtomicReference<String> observedThread = new AtomicReference<>();
        AtomicReference<String> observedTrace = new AtomicReference<>();
        ForestFuture<String> rejectedFuture;
        try {
            rejectedFuture = config.get("http://localhost:" + server.getPort() + "/caller-runs")
                    .async()
                    .onSuccess((data, req, res) -> {
                        observedThread.set(Thread.currentThread().getName());
                        observedTrace.set(MDC.get("traceId"));
                        // 回调内部修改 MDC，验证退出后调用线程原 MDC 被完整恢复
                        MDC.put("traceId", "mutated-inside-callback");
                        MDC.put("extra", "should-be-reverted");
                    })
                    .execute(ForestFuture.class);
        } finally {
            releaseWorker.countDown();
        }

        rejectedFuture.await(5, TimeUnit.SECONDS);
        slowFuture.await(5, TimeUnit.SECONDS);

        assertThat(observedThread.get()).isEqualTo(callerThreadName);
        assertThat(observedTrace.get()).isEqualTo("caller-preserved");
        // 调用线程原有 MDC 必须保留，不能被 finally 误清空或被回调污染
        assertThat(MDC.get("traceId")).isEqualTo("caller-preserved");
        assertThat(MDC.get("tenant")).isEqualTo("t-1");
        assertThat(MDC.get("extra")).isNull();
    }

    @Test
    public void testKotlinCoroutineAsyncMdcPropagation() throws Exception {
        ForestConfiguration config = ForestConfiguration.createConfiguration();
        config.setBackendName(backendName);
        config.setCacheEnabled(false);
        config.setRetryCount(0);

        server.enqueue(new MockResponse().setResponseCode(200).setBody("kt-1"));
        MDC.put("traceId", "trace-kt-001");
        AtomicReference<String> ktTrace = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);

        ForestFuture<String> future = config.get("http://localhost:" + server.getPort() + "/kt-mdc")
                .async()
                .asyncMode(ForestAsyncMode.KOTLIN_COROUTINE)
                .onSuccess((data, req, res) -> {
                    ktTrace.set(MDC.get("traceId"));
                    latch.countDown();
                })
                .execute(ForestFuture.class);

        future.await(5, TimeUnit.SECONDS);
        assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(ktTrace.get()).isEqualTo("trace-kt-001");
    }

    @Test
    public void testKotlinCoroutineExceptionReleasesChannelPermitAndDoesNotHang() throws Exception {
        // 将协程通道容量缩至 2，连续触发 4 次异常后再发正常请求，验证异常不会泄漏 channel 名额导致永久挂起
        KotlinCoroutineHttpExecutor.Companion.restartPool();
        try {
            ForestConfiguration config = ForestConfiguration.createConfiguration();
            config.setBackendName(backendName);
            config.setCacheEnabled(false);
            config.setRetryCount(0);
            config.setMaxAsyncQueueSize(2);

            for (int i = 0; i < 4; i++) {
                server.enqueue(new MockResponse().setResponseCode(200).setBody("boom-" + i));
                ForestFuture<String> failedFuture = config.get("http://localhost:" + server.getPort() + "/kt-boom-" + i)
                        .async()
                        .asyncMode(ForestAsyncMode.KOTLIN_COROUTINE)
                        .onSuccess((data, req, res) -> {
                            throw new RuntimeException("simulated-callback-error");
                        })
                        .execute(ForestFuture.class);
                try {
                    failedFuture.toCompletableFuture(ForestResponse.class).get(2, TimeUnit.SECONDS);
                } catch (ExecutionException expected) {
                    assertThat(expected.getCause()).hasMessageContaining("simulated-callback-error");
                }
            }

            server.enqueue(new MockResponse().setResponseCode(200).setBody("kt-recovered"));
            ForestFuture<String> okFuture = config.get("http://localhost:" + server.getPort() + "/kt-ok")
                    .async()
                    .asyncMode(ForestAsyncMode.KOTLIN_COROUTINE)
                    .execute(ForestFuture.class);
            assertThat(okFuture.await(2, TimeUnit.SECONDS).getContent()).isEqualTo("kt-recovered");
        } finally {
            KotlinCoroutineHttpExecutor.Companion.restartPool();
        }
    }

    @Test
    public void testForestFutureToCompletableFuturePropagatesMdc() throws Exception {
        ForestConfiguration config = createSingleThreadAsyncConfig();
        AtomicReference<String> converterTrace = new AtomicReference<>();
        // 在自定义转换器中读取 commonPool 线程执行 await().get(type) 时的 MDC
        config.getConverterMap().put(ForestDataType.JSON, new ForestJacksonConverter() {
            @Override
            public <T> T convertToJavaObject(byte[] source, Type targetType, Charset charset) {
                converterTrace.set(MDC.get("traceId"));
                return super.convertToJavaObject(source, targetType, charset);
            }

            @Override
            public <T> T convertToJavaObject(String source, Type targetType) {
                converterTrace.set(MDC.get("traceId"));
                return super.convertToJavaObject(source, targetType);
            }
        });

        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"ok\":true}"));

        MDC.put("traceId", "trace-cf-001");
        ForestFuture<?> ff = config.get("http://localhost:" + server.getPort() + "/cf-mdc")
                .async()
                .executeAsFuture();
        CompletableFuture<Map> cf = ff.toCompletableFuture(Map.class);
        Map<?, ?> parsed = cf.get(5, TimeUnit.SECONDS);
        assertThat(parsed.get("ok")).isEqualTo(true);
        assertThat(converterTrace.get()).isEqualTo("trace-cf-001");
    }

    @Test
    public void testAsyncSseMdcPropagationAndCleanup() throws Exception {
        ForestConfiguration config = createSingleThreadAsyncConfig();
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream; charset=UTF-8")
                .setBody("data: hello-mdc\n\n"));

        ExecutorService singlePool = Executors.newSingleThreadExecutor();
        try {
            MDC.put("traceId", "trace-sse-001");
            AtomicReference<String> sseTrace = new AtomicReference<>();
            config.get("http://localhost:" + server.getPort() + "/sse-mdc")
                    .sse()
                    .setOnMessage(event -> sseTrace.set(MDC.get("traceId")))
                    .asyncListen(singlePool)
                    .await();

            assertThat(sseTrace.get()).isEqualTo("trace-sse-001");

            // 确认单线程池线程在 SSE 结束后 MDC 已恢复干净
            String leaked = singlePool.submit(() -> MDC.get("traceId")).get(5, TimeUnit.SECONDS);
            assertThat(leaked).isNull();
        } finally {
            singlePool.shutdownNow();
        }
    }

    @Test
    public void testGracefulDegradationWhenSlf4jAbsentFromClasspath() throws Exception {
        // 使用隔离 ClassLoader 屏蔽 org.slf4j.*，模拟纯 Java 无 SLF4J 依赖的运行环境
        ClassLoader parent = MdcContextUtils.class.getClassLoader();
        ClassLoader slf4jBlockedLoader = new ClassLoader(parent) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("org.slf4j.")) {
                    throw new ClassNotFoundException("Blocked for test: " + name);
                }
                if (name.startsWith("com.dtflys.forest.")) {
                    String resource = name.replace('.', '/') + ".class";
                    try (InputStream in = parent.getResourceAsStream(resource)) {
                        if (in == null) {
                            throw new ClassNotFoundException(name);
                        }
                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                        byte[] buf = new byte[4096];
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            out.write(buf, 0, n);
                        }
                        byte[] bytes = out.toByteArray();
                        Class<?> c = defineClass(name, bytes, 0, bytes.length);
                        if (resolve) {
                            resolveClass(c);
                        }
                        return c;
                    } catch (IOException e) {
                        throw new ClassNotFoundException(name, e);
                    }
                }
                return super.loadClass(name, resolve);
            }
        };

        Class<?> isolatedClass = slf4jBlockedLoader.loadClass(MdcContextUtils.class.getName());
        Method isAvailable = isolatedClass.getMethod("isAvailable");
        Method capture = isolatedClass.getMethod("capture");
        Method apply = isolatedClass.getMethod("apply", Map.class);
        Method restore = isolatedClass.getMethod("restore", Map.class);
        Method wrapSupplier = isolatedClass.getMethod("wrapSupplier", Supplier.class);

        assertThat((Boolean) isAvailable.invoke(null)).isFalse();
        assertThat(capture.invoke(null)).isNull();
        assertThat(apply.invoke(null, Collections.singletonMap("traceId", "x"))).isNull();
        restore.invoke(null, Collections.singletonMap("traceId", "x"));

        @SuppressWarnings("unchecked")
        Supplier<String> wrapped = (Supplier<String>) wrapSupplier.invoke(null, (Supplier<String>) () -> "degraded-ok");
        assertThat(wrapped.get()).isEqualTo("degraded-ok");

        // 同时验证 ForestURL 在无 SLF4J 类路径下能够正常类初始化、解析并在缺 host 时调用 warn 日志降级到 ForestJDKLogger，不抛 NoClassDefFoundError
        ClassLoader prevTccl = Thread.currentThread().getContextClassLoader();
        Thread.currentThread().setContextClassLoader(slf4jBlockedLoader);
        try {
            Class<?> isolatedUrlClass = Class.forName(ForestURL.class.getName(), true, slf4jBlockedLoader);
            Object isolatedUrl = isolatedUrlClass.getMethod("parse", String.class).invoke(null, "/no-slf4j");
            isolatedUrlClass.getMethod("checkAndComplete").invoke(isolatedUrl);
            assertThat(isolatedUrlClass.getMethod("getHost").invoke(isolatedUrl)).isEqualTo("localhost");
        } finally {
            Thread.currentThread().setContextClassLoader(prevTccl);
        }
    }
}
