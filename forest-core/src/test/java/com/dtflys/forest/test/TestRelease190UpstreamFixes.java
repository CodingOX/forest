package com.dtflys.forest.test;

import com.dtflys.forest.annotation.Get;
import com.dtflys.forest.annotation.LogEnabled;
import com.dtflys.forest.annotation.Var;
import com.dtflys.forest.auth.BasicAuth;
import com.dtflys.forest.backend.AsyncHttpExecutor;
import com.dtflys.forest.backend.ContentType;
import com.dtflys.forest.backend.HttpExecutor;
import com.dtflys.forest.backend.ResponseHandler;
import com.dtflys.forest.backend.SocksAuthenticator;
import com.dtflys.forest.backend.okhttp3.body.OkHttpStreamingBody;
import com.dtflys.forest.backend.okhttp3.response.OkHttp3ForestResponseFactory;
import com.dtflys.forest.backend.okhttp3.response.OkHttp3ResponseHandler;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.converter.auto.DefaultAutoConverter;
import com.dtflys.forest.converter.binary.DefaultBinaryConverter;
import com.dtflys.forest.converter.json.ForestJacksonConverter;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.handler.LifeCycleHandler;
import com.dtflys.forest.http.ForestAddress;
import com.dtflys.forest.http.ForestProxy;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.http.ForestResponseFactory;
import com.dtflys.forest.http.ForestURL;
import com.dtflys.forest.http.body.ObjectRequestBody;
import com.dtflys.forest.interceptor.Interceptor;
import com.dtflys.forest.logging.LogConfiguration;
import com.dtflys.forest.reflection.MethodLifeCycleHandler;
import com.dtflys.forest.utils.TypeReference;
import com.dtflys.forest.utils.URLEncoder;
import okhttp3.MediaType;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okio.Buffer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.slf4j.MDC;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * v1.9.0 上游高价值 Bug 修复专项离线回归测试（覆盖 P1 + P2 共 14 项核心边界）
 */
public class TestRelease190UpstreamFixes {

    @Rule
    public MockWebServer server = new MockWebServer();

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    public interface ElvisVarClient {
        @Get("http://localhost:{port}/elvis?name={name ?? 'fallback'}")
        String queryWithElvis(@Var("port") int port, @Var("name") String name);
    }

    @LogEnabled(
            value = true,
            logRequest = true,
            logRequestHeaders = false,
            logRequestBody = false,
            logResponseStatus = true,
            logResponseHeaders = true,
            logResponseContent = false
    )
    public interface FullLogConfigClient {
        @Get("http://localhost:{port}/log-check")
        ForestRequest<String> buildRequest(@Var("port") int port);
    }

    public interface EmptyPasswordBasicAuthClient {
        @Get("http://localhost:{port}/basic-auth")
        @com.dtflys.forest.extensions.BasicAuth(username = "{token}", password = "")
        String callWithEmptyPassword(@Var("port") int port, @Var("token") String token);
    }

    public static class CustomBusinessException extends RuntimeException {
        public CustomBusinessException(String message) {
            super(message);
        }
    }

    public static class ThrowingOnSuccessInterceptor implements Interceptor<Object> {
        @Override
        public void onSuccess(Object data, ForestRequest request, ForestResponse response) {
            throw new CustomBusinessException("boom-from-interceptor");
        }
    }

    /**
     * P1-1: 验证 OkHttpStreamingBody 流式写出、关闭流以及 OkHttp3 端到端 InputStream 上传
     */
    @Test
    public void testOkHttpStreamingBodyAndInputStreamUpload() throws Exception {
        byte[] payload = new byte[64 * 1024 + 123];
        Arrays.fill(payload, (byte) 'A');
        AtomicBoolean closed = new AtomicBoolean(false);
        InputStream trackedStream = new ByteArrayInputStream(payload) {
            @Override
            public void close() throws IOException {
                closed.set(true);
                super.close();
            }
        };

        OkHttpStreamingBody streamingBody = new OkHttpStreamingBody(
                MediaType.parse("application/octet-stream"), trackedStream, payload.length);
        assertThat(streamingBody.contentLength()).isEqualTo(payload.length);
        assertThat(streamingBody.isOneShot()).isTrue();

        Buffer sink = new Buffer();
        streamingBody.writeTo(sink);
        assertThat(closed.get()).isTrue();
        assertThat(sink.readByteArray()).isEqualTo(payload);

        // 端到端测试 OkHttp3 后端上传 InputStream
        server.enqueue(new MockResponse().setBody("uploaded"));
        AtomicBoolean uploadStreamClosed = new AtomicBoolean(false);
        InputStream uploadStream = new ByteArrayInputStream(payload) {
            @Override
            public void close() throws IOException {
                uploadStreamClosed.set(true);
                super.close();
            }
        };
        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        conf.setBackendName("okhttp3");
        String result = conf.post("http://localhost:" + server.getPort() + "/stream-upload")
                .contentTypeMultipartFormData()
                .addFile("file", uploadStream, "big.bin")
                .executeAsString();
        assertThat(result).isEqualTo("uploaded");
        assertThat(uploadStreamClosed.get()).isTrue();
        RecordedRequest recorded = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(recorded.getBodySize()).isGreaterThanOrEqualTo(payload.length);
    }

    /**
     * P1-2: 验证 DefaultAutoConverter / DefaultBinaryConverter / ForestJacksonConverter 正确遵循指定 charset（如 GBK）
     */
    @Test
    public void testConvertersRespectExplicitCharset() throws Exception {
        Charset gbk = Charset.forName("GBK");
        String chineseJson = "{\"msg\":\"你好中国\"}";
        byte[] gbkBytes = chineseJson.getBytes(gbk);
        File gbkFile = temporaryFolder.newFile("gbk-sample.txt");
        Files.write(gbkFile.toPath(), "中文测试GBK".getBytes(gbk));

        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        DefaultAutoConverter autoConverter = new DefaultAutoConverter(conf);
        String decodedAuto = autoConverter.convertToJavaObject(gbkBytes, String.class, gbk);
        assertThat(decodedAuto).isEqualTo(chineseJson);
        assertThat(autoConverter.fileToString(gbkFile, gbk)).isEqualTo("中文测试GBK");

        DefaultBinaryConverter binaryConverter = new DefaultBinaryConverter(autoConverter);
        String decodedBinary = binaryConverter.convertToJavaObject(gbkBytes, String.class, gbk);
        assertThat(decodedBinary).isEqualTo(chineseJson);
        String decodedBinaryFile = binaryConverter.convertToJavaObject(gbkFile, String.class);
        assertThat(decodedBinaryFile).isNotNull();

        ForestJacksonConverter jacksonConverter = new ForestJacksonConverter();
        Map<String, String> mapByClass = jacksonConverter.convertToJavaObject(
                new ByteArrayInputStream(gbkBytes), Map.class, gbk);
        assertThat(mapByClass).containsEntry("msg", "你好中国");

        Map<String, String> mapByType = jacksonConverter.convertToJavaObject(
                new ByteArrayInputStream(gbkBytes),
                new TypeReference<Map<String, String>>() {}.getType(),
                gbk);
        assertThat(mapByType).containsEntry("msg", "你好中国");
    }

    /**
     * P1-3: 验证 OkHttp3BodyBuilder 3 处修复（带 charset 原始头直出、非法 Content-Type 抛错、空 multipart 为 text/plain）
     */
    @Test
    public void testOkHttp3BodyBuilderEdgeCases() throws Exception {
        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        conf.setBackendName("okhttp3");

        // 1) 空 multipart（body 非空但所有 part 被跳过，触发 partsCount == 0 兜底）应输出合法 text/plain 而非误拼的 text/pain
        server.enqueue(new MockResponse().setBody("ok"));
        conf.post("http://localhost:" + server.getPort() + "/empty-mp")
                .contentTypeMultipartFormData()
                .addBody(new ObjectRequestBody(null))
                .executeAsString();
        RecordedRequest emptyMpReq = server.takeRequest(5, TimeUnit.SECONDS);
        String emptyMpBody = emptyMpReq.getBody().readUtf8();
        assertThat(emptyMpBody).contains("text/plain");
        assertThat(emptyMpBody).doesNotContain("text/pain");

        // 2) 非法 Content-Type（缺少斜杠）应抛出清晰 ForestRuntimeException
        assertThatThrownBy(() -> conf.post("http://localhost:" + server.getPort() + "/bad-ct")
                .contentType("x-www-form-urlencoded")
                .addBody("raw-bytes".getBytes(StandardCharsets.UTF_8))
                .executeAsString())
                .isInstanceOf(ForestRuntimeException.class)
                .hasMessageContaining("is not a valid content type");

        // 3) 原始 Content-Type 已定义 charset 时按声明字符集编码并直出
        server.enqueue(new MockResponse().setBody("ok-gbk"));
        conf.post("http://localhost:" + server.getPort() + "/raw-gbk")
                .contentType("text/plain; charset=GBK")
                .addRawBody("中文内容")
                .executeAsString();
        RecordedRequest gbkReq = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(gbkReq.getHeader("Content-Type")).containsIgnoringCase("charset=GBK");
        assertThat(gbkReq.getBody().readByteArray()).isEqualTo("中文内容".getBytes(Charset.forName("GBK")));
    }

    /**
     * P1-4: 验证 HttpClient 后端在显式 multipart/form-data Content-Type 下不会丢失 boundary
     */
    @Test
    public void testHttpclientMultipartIncludesBoundary() throws Exception {
        server.enqueue(new MockResponse().setBody("ok"));
        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        conf.setBackendName("httpclient");

        ForestRequest<?> request = conf.post("http://localhost:" + server.getPort() + "/hc-mp")
                .contentTypeMultipartFormData()
                .addFile("file", "hello-boundary".getBytes(StandardCharsets.UTF_8), "demo.txt");
        String res = request.executeAsString();
        assertThat(res).isEqualTo("ok");

        RecordedRequest recorded = server.takeRequest(5, TimeUnit.SECONDS);
        String contentTypeHeader = recorded.getHeader("Content-Type");
        assertThat(contentTypeHeader).contains("multipart/form-data").contains("boundary=");
        assertThat(request.getBoundary()).isNotBlank();
        assertThat(contentTypeHeader).contains(request.getBoundary());
        assertThat(recorded.getBody().readUtf8()).contains("--" + request.getBoundary());
    }

    /**
     * P1-5: 验证 AsyncHttpExecutor 线程池内未捕获异常转交 onError 且透传 MDC，同时对已进入 handleSyncWithException 的错误不重复回调
     */
    @Test
    public void testAsyncExecutorHandlesUncaughtExceptionWithoutDuplicateCallbacks() throws Exception {
        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        conf.setBackendName("okhttp3");

        // 场景 A：同步执行器在未产出 response 前直接抛异常，必须兜底转交 onError 且透传 MDC
        CountDownLatch errorLatch = new CountDownLatch(1);
        AtomicReference<Throwable> caughtError = new AtomicReference<>();
        AtomicReference<String> mdcInError = new AtomicReference<>();

        ForestRequest<?> failingReq = conf.get("http://localhost:" + server.getPort() + "/async-boom")
                .async()
                .onError((ex, req, res) -> {
                    caughtError.set(ex);
                    mdcInError.set(MDC.get("traceId"));
                    errorLatch.countDown();
                });

        MethodLifeCycleHandler<String> lcHandler = new MethodLifeCycleHandler<>(String.class, String.class);
        ResponseHandler<?> respHandler = new OkHttp3ResponseHandler(failingReq, lcHandler);
        HttpExecutor throwingSyncExecutor = new HttpExecutor() {
            @Override
            public ForestRequest getRequest() {
                return failingReq;
            }

            @Override
            public void execute(LifeCycleHandler lifeCycleHandler) {
                throw new IllegalStateException("pool-stage-failure");
            }

            @Override
            public ResponseHandler getResponseHandler() {
                return respHandler;
            }

            @Override
            public ForestResponseFactory getResponseFactory() {
                return new OkHttp3ForestResponseFactory();
            }

            @Override
            public void close() {
            }
        };

        MDC.put("traceId", "async-exc-trace-99");
        try {
            AsyncHttpExecutor<String> asyncExecutor = new AsyncHttpExecutor<>(conf, throwingSyncExecutor, respHandler);
            asyncExecutor.execute(lcHandler);
        } finally {
            MDC.clear();
        }
        assertThat(errorLatch.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(caughtError.get()).hasMessageContaining("pool-stage-failure");
        assertThat(mdcInError.get()).isEqualTo("async-exc-trace-99");

        // 场景 B：服务端返回 500、仅配置 Interceptor.onError（无 onError 回调）时，拦截器 onError 仅触发 1 次
        server.enqueue(new MockResponse().setResponseCode(500).setBody("server-err"));
        AtomicInteger onErrorCount = new AtomicInteger(0);
        CountDownLatch afterLatch = new CountDownLatch(1);
        conf.get("http://localhost:" + server.getPort() + "/async-500")
                .async()
                .addInterceptor(new Interceptor<Object>() {
                    @Override
                    public void onError(ForestRuntimeException ex, ForestRequest request, ForestResponse response) {
                        onErrorCount.incrementAndGet();
                    }

                    @Override
                    public void afterExecute(ForestRequest request, ForestResponse response) {
                        afterLatch.countDown();
                    }
                })
                .executeAsFuture();
        assertThat(afterLatch.await(10, TimeUnit.SECONDS)).isTrue();
        // 给衍生 exceptionally 回调短暂窗口，确认不会再次触发
        Thread.sleep(150);
        assertThat(onErrorCount.get()).isEqualTo(1);
    }

    /**
     * P1-6: 验证 HttpClient 与 OkHttp3 双后端对自定义非 ForestRuntimeException 透传一致
     */
    @Test
    public void testHttpclientAndOkHttpThrowConsistentCustomException() {
        for (String backend : new String[]{"okhttp3", "httpclient"}) {
            server.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));
            ForestConfiguration conf = ForestConfiguration.createConfiguration();
            conf.setBackendName(backend);

            assertThatThrownBy(() -> conf.get("http://localhost:" + server.getPort() + "/ex-" + backend)
                    .addInterceptor(ThrowingOnSuccessInterceptor.class)
                    .executeAsString())
                    .as("backend=" + backend)
                    .isExactlyInstanceOf(CustomBusinessException.class)
                    .hasMessage("boom-from-interceptor");
        }
    }

    /**
     * P1-7: 验证 ForestURL.setScheme / setAddress 切换到 https 时同步刷新 ssl 与默认端口 443
     */
    @Test
    public void testForestUrlSetSchemeRefreshesSslAndHttpsDefaultPort() {
        ForestURL url = ForestURL.create("http://example.com/api");
        assertThat(url.isSSL()).isFalse();
        assertThat(url.getPort()).isEqualTo(80);

        url.setScheme("https");
        assertThat(url.isSSL()).isTrue();
        assertThat(url.getPort()).isEqualTo(443);

        ForestURL addrUrl = ForestURL.parse(ForestConfiguration.createConfiguration(), "/items");
        addrUrl.setAddress(new ForestAddress("https", "secure.example.com", -1, null), true);
        assertThat(addrUrl.isSSL()).isTrue();
        assertThat(addrUrl.getPort()).isEqualTo(443);
    }

    /**
     * P1-8: 验证 Elvis 表达式配合 @Var 非全局变量判空 + JSONPath 空值/缺键返回 null 而非 NPE
     */
    @Test
    public void testElvisWithVarAndJsonPathNullSafety() throws Exception {
        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        ElvisVarClient client = conf.createInstance(ElvisVarClient.class);

        server.enqueue(new MockResponse().setBody("ok1"));
        assertThat(client.queryWithElvis(server.getPort(), "alice")).isEqualTo("ok1");
        assertThat(server.takeRequest(5, TimeUnit.SECONDS).getPath()).isEqualTo("/elvis?name=alice");

        server.enqueue(new MockResponse().setBody("ok2"));
        assertThat(client.queryWithElvis(server.getPort(), null)).isEqualTo("ok2");
        assertThat(server.takeRequest(5, TimeUnit.SECONDS).getPath()).isEqualTo("/elvis?name=fallback");

        // JSONPath 取 null 与缺失字段均返回 null，不抛 NPE
        server.enqueue(new MockResponse()
                .addHeader("Content-Type", "application/json; charset=UTF-8")
                .setBody("{\"a\":null,\"b\":\"hello\"}"));
        ForestResponse<String> response = conf.get("http://localhost:" + server.getPort() + "/json-null")
                .execute(new TypeReference<ForestResponse<String>>() {});
        assertThat(response.getByPath("$.a", String.class)).isNull();
        assertThat(response.getByPath("$.missing", String.class)).isNull();
        assertThat(response.getByPath("$.b", String.class)).isEqualTo("hello");
    }

    /**
     * P1-9: 验证高并发 ForestDynamicURL 渲染不丢 host、ForestProxy.cacheKey 隔离代理类型与账号、SocksAuthenticator 兼容空密码
     */
    @Test
    public void testDynamicUrlConcurrencyAndProxyCacheKeyIsolation() throws Exception {
        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            for (int round = 0; round < 30; round++) {
                ForestRequest<?> req = conf.get("http://{host}:8080/ping").var("host", "api.internal.test");
                ForestURL dynamicUrl = req.url();
                CountDownLatch start = new CountDownLatch(1);
                List<CompletableFuture<String>> futures = new ArrayList<>();
                for (int t = 0; t < 16; t++) {
                    futures.add(CompletableFuture.supplyAsync(() -> {
                        try {
                            start.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return dynamicUrl.getHost() + ":" + dynamicUrl.getPort();
                    }, pool));
                }
                start.countDown();
                for (CompletableFuture<String> f : futures) {
                    assertThat(f.get(10, TimeUnit.SECONDS)).isEqualTo("api.internal.test:8080");
                }
            }
        } finally {
            pool.shutdownNow();
        }

        // ForestProxy.cacheKey 必须区分代理类型、用户名、密码与字符集
        ForestProxy httpA = ForestProxy.http("10.0.0.1", 8080).username("u1").password("p1");
        ForestProxy httpB = ForestProxy.http("10.0.0.1", 8080).username("u2").password("p2");
        ForestProxy socksA = ForestProxy.socks("10.0.0.1", 8080).username("u1").password("p1");
        ForestProxy httpGbk = ForestProxy.http("10.0.0.1", 8080).username("u1").password("p1").charset("GBK");
        assertThat(httpA.cacheKey()).isNotEqualTo(httpB.cacheKey());
        assertThat(httpA.cacheKey()).isNotEqualTo(socksA.cacheKey());
        assertThat(httpA.cacheKey()).isNotEqualTo(httpGbk.cacheKey());

        // SocksAuthenticator 空密码不应抛出 NullPointerException
        SocksAuthenticator.getInstance().setPasswordAuthenticator("socks-user", null);
        SocksAuthenticator.getInstance().removePasswordAuthenticator();
    }

    /**
     * P2-10: 验证 URLEncoder 仅将 ASCII 0-9 识别为十六进制，非 ASCII 数字前的 % 必须编码为 %25
     */
    @Test
    public void testUrlEncoderOnlyTreatsAsciiDigitsAsHex() {
        assertThat(URLEncoder.QUERY_VALUE.encode("%１２", StandardCharsets.UTF_8))
                .isEqualTo("%25%EF%BC%91%EF%BC%92");
        assertThat(URLEncoder.QUERY_VALUE.encode("%١٢", StandardCharsets.UTF_8))
                .isEqualTo("%25%D9%A1%D9%A2");
        assertThat(URLEncoder.QUERY_VALUE.encode("%2F%2f", StandardCharsets.UTF_8))
                .isEqualTo("%2F%2f");
    }

    /**
     * P2-11: 验证接口级 @LogEnabled 复制全部 7 个开关 + 禁用日志时异常不向 stderr 裸打堆栈
     */
    @Test
    public void testInterfaceLogEnabledCopiesAllPropertiesAndNoStderrLeak() {
        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        FullLogConfigClient client = conf.createInstance(FullLogConfigClient.class);
        ForestRequest<String> request = client.buildRequest(server.getPort());
        LogConfiguration logConfig = request.getLogConfiguration();

        assertThat(logConfig.isLogEnabled()).isTrue();
        assertThat(logConfig.isLogRequest()).isTrue();
        assertThat(logConfig.isLogRequestHeaders()).isFalse();
        assertThat(logConfig.isLogRequestBody()).isFalse();
        assertThat(logConfig.isLogResponseStatus()).isTrue();
        assertThat(logConfig.isLogResponseHeaders()).isTrue();
        assertThat(logConfig.isLogResponseContent()).isFalse();

        // 禁用日志时触发拦截器异常，不应通过 printStackTrace 向 System.err 泄漏堆栈
        PrintStream originalErr = System.err;
        ByteArrayOutputStream capturedErr = new ByteArrayOutputStream();
        server.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));
        try {
            System.setErr(new PrintStream(capturedErr, true));
            ForestConfiguration silentConf = ForestConfiguration.createConfiguration();
            silentConf.setLogEnabled(false);
            assertThatThrownBy(() -> silentConf.get("http://localhost:" + server.getPort() + "/silent-err")
                    .addInterceptor(ThrowingOnSuccessInterceptor.class)
                    .executeAsString())
                    .isInstanceOf(CustomBusinessException.class);
        } finally {
            System.setErr(originalErr);
        }
        assertThat(new String(capturedErr.toByteArray(), StandardCharsets.UTF_8))
                .doesNotContain("boom-from-interceptor");
    }

    /**
     * P2-12: 验证 ForestResponse.getFilename() 剥离路径穿越前缀，同时保留 getRawFilename() 供严格拦截使用
     */
    @Test
    public void testForestResponseGetFilenameStripsPathTraversal() {
        ForestResponse<?> traversalRes = createStubResponse("attachment; filename=\"../../../poc/pwned.txt\"");
        assertThat(traversalRes.getFilename()).isEqualTo("pwned.txt");
        assertThat(traversalRes.getRawFilename()).isEqualTo("../../../poc/pwned.txt");

        assertThat(createStubResponse("attachment; filename=\"..\\..\\poc\\win.txt\"").getFilename())
                .isEqualTo("win.txt");
        assertThat(createStubResponse("attachment; filename=\"/etc/passwd\"").getFilename())
                .isEqualTo("passwd");
        assertThat(createStubResponse("attachment; filename=\"..\"").getFilename())
                .isNull();
        assertThat(createStubResponse("attachment; filename=\"report.pdf\"").getFilename())
                .isEqualTo("report.pdf");
    }

    /**
     * P2-13: 验证 OkHttp3 与 HttpClient 均保留响应 Content-Type 中的 boundary 参数 + BasicAuth 空密码不拼接 "null"
     */
    @Test
    public void testResponseContentTypePreservesBoundaryAndBasicAuthEmptyPassword() throws Exception {
        for (String backend : new String[]{"okhttp3", "httpclient"}) {
            server.enqueue(new MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "multipart/mixed; boundary=forest-boundary-42")
                    .setBody("--forest-boundary-42\r\nhello\r\n--forest-boundary-42--"));
            ForestConfiguration conf = ForestConfiguration.createConfiguration();
            conf.setBackendName(backend);

            ForestResponse<String> response = conf.get("http://localhost:" + server.getPort() + "/mp-res-" + backend)
                    .execute(new TypeReference<ForestResponse<String>>() {});
            server.takeRequest(5, TimeUnit.SECONDS);
            ContentType ct = response.getContentType();
            assertThat(ct).as("backend=" + backend).isNotNull();
            assertThat(ct.toString()).as("backend=" + backend).contains("boundary=forest-boundary-42");
        }

        // BasicAuth null 密码与注解空密码均应编码为 "token:" 而非 "token:null"
        BasicAuth nullPwdAuth = new BasicAuth("api-token", null);
        assertThat(nullPwdAuth.getUserInfo()).isEqualTo("api-token:");

        server.enqueue(new MockResponse().setBody("authed"));
        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        EmptyPasswordBasicAuthClient authClient = conf.createInstance(EmptyPasswordBasicAuthClient.class);
        assertThat(authClient.callWithEmptyPassword(server.getPort(), "sonarqube-token")).isEqualTo("authed");
        RecordedRequest authReq = server.takeRequest(5, TimeUnit.SECONDS);
        String authHeader = authReq.getHeader("Authorization");
        assertThat(authHeader).startsWith("Basic ");
        String decoded = new String(Base64.getDecoder().decode(authHeader.substring("Basic ".length())), StandardCharsets.UTF_8);
        assertThat(decoded).isEqualTo("sonarqube-token:");
    }

    private ForestResponse<Object> createStubResponse(String contentDisposition) {
        ForestResponse<Object> response = new ForestResponse<Object>(null, null, null, false) {
            @Override
            public void close() {
            }

            @Override
            public InputStream getInputStream() {
                return null;
            }

            @Override
            public byte[] getByteArray() {
                return new byte[0];
            }

            @Override
            public boolean isReceivedResponseData() {
                return false;
            }
        };
        response.getHeaders().addHeader("Content-Disposition", contentDisposition);
        return response;
    }
}
