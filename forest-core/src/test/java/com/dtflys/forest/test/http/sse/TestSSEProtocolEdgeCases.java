package com.dtflys.forest.test.http.sse;

import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.exceptions.ForestNetworkException;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestSSE;
import com.dtflys.forest.sse.SSELinesMode;
import com.dtflys.forest.test.ForestClientTest;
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
}
