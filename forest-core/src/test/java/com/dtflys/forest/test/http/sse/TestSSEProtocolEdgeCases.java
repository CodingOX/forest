package com.dtflys.forest.test.http.sse;

import com.dtflys.forest.backend.HttpBackend;
import com.dtflys.forest.backend.httpclient.HttpclientBackend;
import com.dtflys.forest.backend.okhttp3.OkHttp3Backend;
import com.dtflys.forest.backend.okhttp3.conn.OkHttp3ConnectionManager;
import com.dtflys.forest.callback.SuccessWhen;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.exceptions.ForestNetworkException;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.http.ForestSSE;
import com.dtflys.forest.interceptor.Interceptor;
import com.dtflys.forest.sse.SSELinesMode;
import com.dtflys.forest.test.ForestClientTest;
import okhttp3.ConnectionPool;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * SSE 流式协议边界与异常断流测试套件。
 *
 * <p>重点覆盖大模型/流式推送场景下的高发边界：TCP 小分片跨多字节 UTF-8 拆行、
 * 注释心跳行穿插、客户端主动关闭连接释放、非 2xx 错误响应处理与自定义线程池异步监听。</p>
 */
public class TestSSEProtocolEdgeCases extends ForestClientTest {

    @Rule
    public MockWebServer server = new MockWebServer();

    private static ForestConfiguration configuration;

    @BeforeClass
    public static void prepareConfig() {
        configuration = ForestConfiguration.createConfiguration();
        configuration.setMaxConnections(4);
        configuration.setMaxRouteConnections(4);
        configuration.setTimeout(5000);
    }

    public TestSSEProtocolEdgeCases(String backend, String jsonConverter) {
        super(backend, jsonConverter, configuration);
    }

    @Test
    public void testChunkedUtf8StreamAcrossTcpFrames() {
        String sseBody =
                "data:第一段中文消息\n\n" +
                "data:第二段包含emoji🚀与符号\n\n" +
                "data:[DONE]\n\n";
        // 以每 4 字节节流分片，强制把 3/4 字节 UTF-8 字符拆分到不同 TCP 帧中
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream; charset=UTF-8")
                .setBody(sseBody)
                .throttleBody(4, 1, TimeUnit.MILLISECONDS));

        List<String> chunks = new ArrayList<>();
        AtomicBoolean opened = new AtomicBoolean(false);
        AtomicBoolean closed = new AtomicBoolean(false);

        configuration.get("http://localhost:{}/sse/chunked", server.getPort())
                .sse()
                .setOnOpen(event -> opened.set(true))
                .setOnClose(event -> closed.set(true))
                .addOnData((event, name, value) -> chunks.add(value))
                .listen(SSELinesMode.SINGLE_LINE);

        assertThat(opened.get()).isTrue();
        assertThat(closed.get()).isTrue();
        assertThat(chunks).containsExactly("第一段中文消息", "第二段包含emoji🚀与符号", "[DONE]");
    }

    @Test
    public void testCommentLinesAndBlankLinesDoNotBreakDataEvents() {
        String sseBody =
                ": keep-alive\n\n" +
                "data:token-1\n\n" +
                ": heartbeat-2\n" +
                "data:token-2\n\n" +
                "\n\n" +
                "data:token-3\n\n";
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream; charset=UTF-8")
                .setBody(sseBody));

        List<String> tokens = new ArrayList<>();
        configuration.get("http://localhost:{}/sse/heartbeat", server.getPort())
                .sse()
                .addOnData((event, name, value) -> tokens.add(value))
                .listen(SSELinesMode.SINGLE_LINE);

        assertThat(tokens).containsExactly("token-1", "token-2", "token-3");
    }

    @Test
    public void testClientCloseStopsConsumingAndReleasesConnection() {
        String sseBody =
                "data:chunk-1\n" +
                "data:[DONE]\n" +
                "data:should-not-consume-1\n" +
                "data:should-not-consume-2\n";
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream; charset=UTF-8")
                .setBody(sseBody));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("follow-up-ok"));

        List<String> received = new ArrayList<>();
        AtomicBoolean closed = new AtomicBoolean(false);

        configuration.get("http://localhost:{}/sse/close-early", server.getPort())
                .sse()
                .setOnClose(event -> closed.set(true))
                .addOnData((event, name, value) -> {
                    received.add(value);
                    if ("[DONE]".equals(value)) {
                        event.close();
                    }
                })
                .listen(SSELinesMode.SINGLE_LINE);

        assertThat(received).containsExactly("chunk-1", "[DONE]");
        assertThat(closed.get()).isTrue();

        // 主动关闭 SSE 后，同配置上的后续常规请求必须正常完成
        String followUp = configuration.get("http://localhost:{}/after-sse", server.getPort())
                .executeAsString();
        assertThat(followUp).isEqualTo("follow-up-ok");
    }

    @Test
    public void testNon2xxErrorHandlingAndConnectionFailure() throws IOException {
        String rateLimitJson = "{\"error\":\"rate_limit_exceeded\"}";
        server.enqueue(new MockResponse()
                .setResponseCode(429)
                .setHeader("Content-Type", "application/json; charset=UTF-8")
                .setBody(rateLimitJson));

        AtomicInteger onErrorCalls = new AtomicInteger(0);
        AtomicBoolean opened = new AtomicBoolean(false);
        AtomicBoolean closed = new AtomicBoolean(false);
        AtomicInteger dataCalls = new AtomicInteger(0);
        AtomicInteger errorStatus = new AtomicInteger(-1);
        AtomicReference<String> errorBody = new AtomicReference<>();

        configuration.get("http://localhost:{}/sse/rate-limit", server.getPort())
                .onError((ex, req, res) -> {
                    onErrorCalls.incrementAndGet();
                    errorStatus.set(res.getStatusCode());
                    // SSE 响应默认按流模式打开，getContent() 仅返回流占位描述，需用 readAsString() 读取错误体
                    errorBody.set(res.readAsString());
                })
                .sse()
                .setOnOpen(event -> opened.set(true))
                .setOnClose(event -> closed.set(true))
                .addOnData((event, name, value) -> dataCalls.incrementAndGet())
                .listen(SSELinesMode.SINGLE_LINE);

        // #10：非 2xx 且注册 onError 时，应精确触发 1 次 onError，且不再进入 onOpen / onClose / 流解析
        assertThat(onErrorCalls.get()).isEqualTo(1);
        assertThat(errorStatus.get()).isEqualTo(429);
        assertThat(errorBody.get()).isEqualTo(rateLimitJson);
        assertThat(opened.get()).isFalse();
        assertThat(closed.get()).isFalse();
        assertThat(dataCalls.get()).isEqualTo(0);

        // #10：非 2xx 且未注册 onError 时，应直接抛出 ForestNetworkException（携带状态码）且不触发 onOpen
        server.enqueue(new MockResponse()
                .setResponseCode(401)
                .setHeader("Content-Type", "application/json; charset=UTF-8")
                .setBody("{\"error\":\"unauthorized\"}"));
        AtomicBoolean unauthOpened = new AtomicBoolean(false);

        assertThatThrownBy(() -> configuration.get("http://localhost:{}/sse/unauth", server.getPort())
                .sse()
                .setOnOpen(event -> unauthOpened.set(true))
                .listen(SSELinesMode.SINGLE_LINE))
                .isInstanceOf(ForestNetworkException.class)
                .satisfies(ex -> assertThat(((ForestNetworkException) ex).getStatusCode()).isEqualTo(401));
        assertThat(unauthOpened.get()).isFalse();

        // 获取一个刚释放的本地端口模拟 Connection refused：毫秒级稳定触发连接层失败
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        AtomicInteger connectErrorCalls = new AtomicInteger(0);
        AtomicReference<Throwable> connectError = new AtomicReference<>();
        AtomicBoolean refusedOpened = new AtomicBoolean(false);
        configuration.get("http://127.0.0.1:{}/sse/refused", closedPort)
                .connectTimeout(500)
                .maxRetryCount(0)
                .onError((ex, req, res) -> {
                    connectErrorCalls.incrementAndGet();
                    connectError.set(ex);
                })
                .sse()
                .setOnOpen(event -> refusedOpened.set(true))
                .listen(SSELinesMode.SINGLE_LINE);
        assertThat(connectErrorCalls.get()).isEqualTo(1);
        assertThat(connectError.get()).isNotNull();
        assertThat(refusedOpened.get()).isFalse();

        // 连接层失败且未注册 onError 时，应直接向上抛出 ForestRuntimeException
        assertThatThrownBy(() -> configuration.get("http://127.0.0.1:{}/sse/refused", closedPort)
                .connectTimeout(500)
                .maxRetryCount(0)
                .sse()
                .listen(SSELinesMode.SINGLE_LINE))
                .isInstanceOf(ForestRuntimeException.class);
    }

    @Test
    public void testAsyncListenWithCustomExecutor() {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream; charset=UTF-8")
                .setBody("data:async-1\ndata:async-2\n"));

        List<String> received = Collections.synchronizedList(new ArrayList<>());
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            ForestSSE sse = configuration.get("http://localhost:{}/sse/async", server.getPort())
                    .sse()
                    .addOnData((event, name, value) -> received.add(value))
                    .asyncListen(SSELinesMode.SINGLE_LINE, executor);
            sse.await();
            assertThat(received).containsExactly("async-1", "async-2");
        } finally {
            executor.shutdownNow();
        }
    }

    public static class Accept304SuccessWhen implements SuccessWhen {
        @Override
        public boolean successWhen(ForestRequest req, ForestResponse res) {
            return res.noException() && (res.status_2xx() || res.statusIs(304));
        }
    }

    private ForestConfiguration createIsolatedSingleConnectionConfig(int timeoutMs) {
        ForestConfiguration singleConnConf = ForestConfiguration.createConfiguration();
        singleConnConf.setMaxConnections(1);
        singleConnConf.setMaxRouteConnections(1);
        singleConnConf.setTimeout(timeoutMs);
        singleConnConf.setMaxRetryCount(0);
        // 显式创建独立后端实例，避开 HttpBackendSelector 全局单例，使双后端各自拥有全新的独立单连接池
        HttpBackend isolatedBackend = this.backend instanceof OkHttp3Backend
                ? new OkHttp3Backend()
                : new HttpclientBackend();
        singleConnConf.setBackend(isolatedBackend);
        return singleConnConf;
    }

    @Test
    public void testErrorResponsesReleaseSingleConnectionPool() {
        // 限制为独立单连接池，验证双后端在 SSE 非 2xx 错误分支（无论回调是否读取错误体、或未注册回调抛错）均及时归还连接
        ForestConfiguration singleConnConf = createIsolatedSingleConnectionConfig(3000);

        String errBody = "{\"error\":\"rate_limit_exceeded\"}";

        // 1) 连续 3 次带响应体 429，onError 仅读取状态码不消费流体，仍必须自动关闭释放连接
        for (int i = 0; i < 3; i++) {
            server.enqueue(new MockResponse()
                    .setResponseCode(429)
                    .setHeader("Content-Type", "application/json; charset=UTF-8")
                    .setBody(errBody));

            AtomicInteger onErrorCalls = new AtomicInteger(0);
            AtomicBoolean opened = new AtomicBoolean(false);
            AtomicBoolean closed = new AtomicBoolean(false);
            AtomicReference<ForestResponse<?>> capturedRes = new AtomicReference<>();

            singleConnConf.get("http://localhost:{}/sse/err-status-only-" + i, server.getPort())
                    .onError((ex, req, res) -> {
                        onErrorCalls.incrementAndGet();
                        assertThat(res.getStatusCode()).isEqualTo(429);
                        capturedRes.set(res);
                    })
                    .sse()
                    .setOnOpen(event -> opened.set(true))
                    .setOnClose(event -> closed.set(true))
                    .listen(SSELinesMode.SINGLE_LINE);

            assertThat(onErrorCalls.get()).isEqualTo(1);
            assertThat(opened.get()).isFalse();
            assertThat(closed.get()).isFalse();
            assertThat(capturedRes.get()).isNotNull();
            assertThat(capturedRes.get().isClosed()).isTrue();
        }

        // 2) onError 主动 readAsString() 读取错误体后同样正常释放连接
        server.enqueue(new MockResponse()
                .setResponseCode(429)
                .setHeader("Content-Type", "application/json; charset=UTF-8")
                .setBody(errBody));
        AtomicReference<String> readBody = new AtomicReference<>();
        AtomicReference<ForestResponse<?>> readBodyRes = new AtomicReference<>();
        singleConnConf.get("http://localhost:{}/sse/err-read-body", server.getPort())
                .onError((ex, req, res) -> {
                    readBody.set(res.readAsString());
                    readBodyRes.set(res);
                })
                .sse()
                .listen(SSELinesMode.SINGLE_LINE);
        assertThat(readBody.get()).isEqualTo(errBody);
        assertThat(readBodyRes.get().isClosed()).isTrue();

        // 3) 未注册 onError 抛出 ForestNetworkException 时，既已关闭底层连接又保留异常响应体可读
        for (int i = 0; i < 2; i++) {
            String unauthBody = "{\"error\":\"unauthorized-" + i + "\"}";
            server.enqueue(new MockResponse()
                    .setResponseCode(401)
                    .setHeader("Content-Type", "application/json; charset=UTF-8")
                    .setBody(unauthBody));

            assertThatThrownBy(() -> singleConnConf.get("http://localhost:{}/sse/err-throw", server.getPort())
                    .sse()
                    .listen(SSELinesMode.SINGLE_LINE))
                    .isInstanceOf(ForestNetworkException.class)
                    .satisfies(ex -> {
                        ForestNetworkException netEx = (ForestNetworkException) ex;
                        assertThat(netEx.getStatusCode()).isEqualTo(401);
                        assertThat(netEx.getResponse().isClosed()).isTrue();
                        assertThat(netEx.getResponse().readAsString()).isEqualTo(unauthBody);
                    });
        }

        // 4) 单连接池后续常规请求必须立即成功，证实无连接泄漏或耗尽
        server.enqueue(new MockResponse().setResponseCode(200).setBody("pool-still-healthy"));
        String followUp = singleConnConf.get("http://localhost:{}/after-sse-errors", server.getPort())
                .executeAsString();
        assertThat(followUp).isEqualTo("pool-still-healthy");

        // 5) 对 OkHttp3 后端额外断言连接池零活跃泄漏（connectionCount == idleConnectionCount 且总数 <= 1）
        if (singleConnConf.getBackend() instanceof OkHttp3Backend) {
            ConnectionPool okPool = ((OkHttp3ConnectionManager) singleConnConf.getBackend().getConnectionManager()).getOkHttpPool();
            assertThat(okPool).isNotNull();
            assertThat(okPool.connectionCount()).isEqualTo(okPool.idleConnectionCount());
            assertThat(okPool.connectionCount()).isLessThanOrEqualTo(1);
        }
    }

    @Test
    public void testOversizedAndChunkedErrorBodyBufferingBounds() {
        ForestConfiguration singleConnConf = createIsolatedSingleConnectionConfig(5000);

        // 1) 小体积 chunked 错误体（contentLength == -1）仍应在关闭前安全缓冲并可读
        String smallChunkedErr = "{\"error\":\"chunked-rate-limit\"}";
        server.enqueue(new MockResponse()
                .setResponseCode(429)
                .setHeader("Content-Type", "application/json; charset=UTF-8")
                .setChunkedBody(smallChunkedErr, 8));
        assertThatThrownBy(() -> singleConnConf.get("http://localhost:{}/sse/err-chunked-small", server.getPort())
                .sse()
                .listen(SSELinesMode.SINGLE_LINE))
                .isInstanceOf(ForestNetworkException.class)
                .satisfies(ex -> {
                    ForestNetworkException netEx = (ForestNetworkException) ex;
                    assertThat(netEx.getStatusCode()).isEqualTo(429);
                    assertThat(netEx.getResponse().isClosed()).isTrue();
                    assertThat(netEx.getResponse().readAsString()).isEqualTo(smallChunkedErr);
                });

        // 2) 超出 1 MiB 上限的带 Content-Length 错误体不得全量缓存在内存中，且必须立即关闭释放连接
        StringBuilder oversizedBuilder = new StringBuilder(1024 * 1024 + 4096);
        for (int i = 0; i < (1024 * 1024 + 4096) / 16; i++) {
            oversizedBuilder.append("0123456789abcdef");
        }
        String oversizedBody = oversizedBuilder.toString();

        server.enqueue(new MockResponse()
                .setResponseCode(500)
                .setHeader("Content-Type", "text/plain; charset=UTF-8")
                .setBody(oversizedBody));
        assertThatThrownBy(() -> singleConnConf.get("http://localhost:{}/sse/err-oversized-fixed", server.getPort())
                .sse()
                .listen(SSELinesMode.SINGLE_LINE))
                .isInstanceOf(ForestNetworkException.class)
                .satisfies(ex -> {
                    ForestNetworkException netEx = (ForestNetworkException) ex;
                    assertThat(netEx.getStatusCode()).isEqualTo(500);
                    assertThat(netEx.getResponse().isClosed()).isTrue();
                    assertThat(netEx.getResponse().readAsString()).isEmpty();
                });

        // 3) 超出 1 MiB 上限的 chunked 错误体同样受有界读取约束，不得全量缓冲且释放连接
        server.enqueue(new MockResponse()
                .setResponseCode(500)
                .setHeader("Content-Type", "text/plain; charset=UTF-8")
                .setChunkedBody(oversizedBody, 16384));
        assertThatThrownBy(() -> singleConnConf.get("http://localhost:{}/sse/err-oversized-chunked", server.getPort())
                .sse()
                .listen(SSELinesMode.SINGLE_LINE))
                .isInstanceOf(ForestNetworkException.class)
                .satisfies(ex -> {
                    ForestNetworkException netEx = (ForestNetworkException) ex;
                    assertThat(netEx.getStatusCode()).isEqualTo(500);
                    assertThat(netEx.getResponse().isClosed()).isTrue();
                    assertThat(netEx.getResponse().readAsString()).isEmpty();
                });

        // 4) 经历超限错误流截断关闭后，单连接池仍健康可用
        server.enqueue(new MockResponse().setResponseCode(200).setBody("after-oversized-ok"));
        String ok = singleConnConf.get("http://localhost:{}/after-oversized", server.getPort()).executeAsString();
        assertThat(ok).isEqualTo("after-oversized-ok");
    }

    @Test
    public void testFinalNon2xxAndRedirectAndCustomSuccessWhen() {
        // 1) 最终 304 且未注册 onError / successWhen：抛 ForestNetworkException(304)，不触发 onSuccess，不进入 onOpen/onClose
        server.enqueue(new MockResponse().setResponseCode(304));
        AtomicBoolean opened304 = new AtomicBoolean(false);
        AtomicBoolean closed304 = new AtomicBoolean(false);
        AtomicInteger onSuccess304Calls = new AtomicInteger(0);
        AtomicInteger interceptorSuccess304Calls = new AtomicInteger(0);
        AtomicInteger interceptorError304Calls = new AtomicInteger(0);
        assertThatThrownBy(() -> configuration.get("http://localhost:{}/sse/not-modified", server.getPort())
                .addInterceptor(new Interceptor<Object>() {
                    @Override
                    public void onSuccess(Object data, ForestRequest req, ForestResponse res) {
                        interceptorSuccess304Calls.incrementAndGet();
                    }

                    @Override
                    public void onError(ForestRuntimeException ex, ForestRequest req, ForestResponse res) {
                        interceptorError304Calls.incrementAndGet();
                    }
                })
                .onSuccess((data, req, res) -> onSuccess304Calls.incrementAndGet())
                .sse()
                .setOnOpen(event -> opened304.set(true))
                .setOnClose(event -> closed304.set(true))
                .listen(SSELinesMode.SINGLE_LINE))
                .isInstanceOf(ForestNetworkException.class)
                .satisfies(ex -> {
                    ForestNetworkException netEx = (ForestNetworkException) ex;
                    assertThat(netEx.getStatusCode()).isEqualTo(304);
                    assertThat(netEx.getResponse().isClosed()).isTrue();
                });
        assertThat(onSuccess304Calls.get()).isEqualTo(0);
        assertThat(interceptorSuccess304Calls.get()).isEqualTo(0);
        assertThat(interceptorError304Calls.get()).isEqualTo(1);
        assertThat(opened304.get()).isFalse();
        assertThat(closed304.get()).isFalse();

        // 2) 关闭自动重定向后收到 302 且注册 onError 与拦截器：不触发 onSuccess，onError 各自精确回调 1 次，释放连接且不进入 onOpen
        server.enqueue(new MockResponse()
                .setResponseCode(302)
                .setHeader("Location", "http://localhost:" + server.getPort() + "/sse/elsewhere")
                .setBody("redirect-body"));
        AtomicInteger onErrorCalls = new AtomicInteger(0);
        AtomicInteger onSuccess302Calls = new AtomicInteger(0);
        AtomicInteger interceptorSuccessCalls = new AtomicInteger(0);
        AtomicInteger interceptorErrorCalls = new AtomicInteger(0);
        AtomicBoolean opened302 = new AtomicBoolean(false);
        AtomicBoolean closed302 = new AtomicBoolean(false);
        AtomicReference<ForestResponse<?>> captured302Res = new AtomicReference<>();
        configuration.get("http://localhost:{}/sse/unfollowed-302", server.getPort())
                .setAutoRedirection(false)
                .addInterceptor(new Interceptor<Object>() {
                    @Override
                    public void onSuccess(Object data, ForestRequest req, ForestResponse res) {
                        interceptorSuccessCalls.incrementAndGet();
                    }

                    @Override
                    public void onError(ForestRuntimeException ex, ForestRequest req, ForestResponse res) {
                        interceptorErrorCalls.incrementAndGet();
                    }
                })
                .onSuccess((data, req, res) -> onSuccess302Calls.incrementAndGet())
                .onError((ex, req, res) -> {
                    onErrorCalls.incrementAndGet();
                    assertThat(res.getStatusCode()).isEqualTo(302);
                    captured302Res.set(res);
                })
                .sse()
                .setOnOpen(event -> opened302.set(true))
                .setOnClose(event -> closed302.set(true))
                .listen(SSELinesMode.SINGLE_LINE);
        assertThat(onSuccess302Calls.get()).isEqualTo(0);
        assertThat(interceptorSuccessCalls.get()).isEqualTo(0);
        assertThat(onErrorCalls.get()).isEqualTo(1);
        assertThat(interceptorErrorCalls.get()).isEqualTo(1);
        assertThat(opened302.get()).isFalse();
        assertThat(closed302.get()).isFalse();
        assertThat(captured302Res.get().isClosed()).isTrue();

        // 3) 正常 302 自动重定向至 200 SSE（即使配置了 maxRetryCount=2 也不得误把 302 当错误重试）
        int requestsBeforeRedirect = server.getRequestCount();
        server.enqueue(new MockResponse()
                .setResponseCode(302)
                .setHeader("Location", "http://localhost:" + server.getPort() + "/sse/redirected-target"));
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream; charset=UTF-8")
                .setBody("data:redirected-ok\n\n"));
        List<String> redirectedEvents = new ArrayList<>();
        AtomicBoolean redirectedOpened = new AtomicBoolean(false);
        AtomicBoolean redirectedClosed = new AtomicBoolean(false);
        configuration.get("http://localhost:{}/sse/redirect-start", server.getPort())
                .setAutoRedirection(true)
                .maxRetryCount(2)
                .sse()
                .setOnOpen(event -> redirectedOpened.set(true))
                .setOnClose(event -> redirectedClosed.set(true))
                .addOnData((event, name, value) -> redirectedEvents.add(value))
                .listen(SSELinesMode.SINGLE_LINE);
        assertThat(redirectedOpened.get()).isTrue();
        assertThat(redirectedClosed.get()).isTrue();
        assertThat(redirectedEvents).containsExactly("redirected-ok");
        assertThat(server.getRequestCount() - requestsBeforeRedirect).isEqualTo(2);

        // 4) 请求级自定义 successWhen 放行 304 时，尊重自定义规则进入 onOpen
        server.enqueue(new MockResponse().setResponseCode(304));
        AtomicBoolean customReqOpened = new AtomicBoolean(false);
        configuration.get("http://localhost:{}/sse/custom-req-304", server.getPort())
                .successWhen((req, res) -> res.noException() && res.statusIs(304))
                .sse()
                .setOnOpen(event -> customReqOpened.set(true))
                .listen(SSELinesMode.SINGLE_LINE);
        assertThat(customReqOpened.get()).isTrue();

        // 5) 全局自定义 successWhen 放行 304 时，同样尊重自定义规则进入 onOpen
        ForestConfiguration globalSuccessConf = ForestConfiguration.createConfiguration();
        globalSuccessConf.setBackend(this.backend);
        globalSuccessConf.setSuccessWhenClass(Accept304SuccessWhen.class);
        server.enqueue(new MockResponse().setResponseCode(304));
        AtomicBoolean customGlobalOpened = new AtomicBoolean(false);
        globalSuccessConf.get("http://localhost:{}/sse/custom-global-304", server.getPort())
                .sse()
                .setOnOpen(event -> customGlobalOpened.set(true))
                .listen(SSELinesMode.SINGLE_LINE);
        assertThat(customGlobalOpened.get()).isTrue();
    }
}
