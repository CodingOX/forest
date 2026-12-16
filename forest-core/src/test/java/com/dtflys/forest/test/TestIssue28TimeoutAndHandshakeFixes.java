package com.dtflys.forest.test;

import com.dtflys.forest.annotation.Get;
import com.dtflys.forest.annotation.Var;
import com.dtflys.forest.backend.httpclient.HttpclientBackend;
import com.dtflys.forest.backend.okhttp3.OkHttp3Backend;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.http.ForestProxy;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestResponse;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Arrays;
import java.util.Collection;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #28 离线回归测试：超时来源优先级、重定向继承超时、负超时归一化、0 无限读超时、TLS/代理 CONNECT 握手防挂起与连接池恢复
 */
@RunWith(Parameterized.class)
public class TestIssue28TimeoutAndHandshakeFixes {

    @Rule
    public MockWebServer server = new MockWebServer();

    private final String backendName;

    public TestIssue28TimeoutAndHandshakeFixes(String backendName) {
        this.backendName = backendName;
    }

    @Parameterized.Parameters(name = "{0}")
    public static Collection<Object[]> backends() {
        return Arrays.asList(new Object[][]{
                {OkHttp3Backend.NAME},
                {HttpclientBackend.NAME}
        });
    }

    private ForestConfiguration newConfig() {
        ForestConfiguration config = ForestConfiguration.createConfiguration();
        config.setBackendName(backendName);
        config.setCacheEnabled(false);
        config.setLogEnabled(false);
        return config;
    }

    public interface Issue28Client {
        @Get(url = "http://127.0.0.1:{port}/method-timeout", timeout = 200)
        ForestResponse<String> getWithMethodTimeout(@Var("port") int port);
    }

    @Test
    public void testGlobalReadTimeoutDoesNotShadowRequestOrMethodTimeout() {
        ForestConfiguration config = newConfig();
        config.setReadTimeout(5000);
        config.setConnectTimeout(5000);

        // 1. 接口方法级 @Get(timeout = 200) 必须优先于全局 readTimeout = 5000
        server.enqueue(new MockResponse()
                .setHeadersDelay(900, TimeUnit.MILLISECONDS)
                .setBody("too-late"));
        Issue28Client client = config.createInstance(Issue28Client.class);
        long t0 = System.nanoTime();
        ForestResponse<String> resp1 = client.getWithMethodTimeout(server.getPort());
        long elapsedMs1 = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        assertThat(resp1.isTimeout()).isTrue();
        assertThat(elapsedMs1).isLessThan(2000L);

        // 2. 编程式 request.setTimeout(200) 同样必须优先于全局 readTimeout = 5000
        server.enqueue(new MockResponse()
                .setHeadersDelay(900, TimeUnit.MILLISECONDS)
                .setBody("too-late-2"));
        long t1 = System.nanoTime();
        ForestResponse<String> resp2 = config.get("http://127.0.0.1:" + server.getPort() + "/prog-timeout")
                .setTimeout(200)
                .execute(ForestResponse.class);
        long elapsedMs2 = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t1);
        assertThat(resp2.isTimeout()).isTrue();
        assertThat(elapsedMs2).isLessThan(2000L);
    }

    @Test
    public void testRedirectInheritsConnectAndReadTimeout() {
        server.enqueue(new MockResponse()
                .setResponseCode(302)
                .setHeader("Location", "/slow-hop"));
        server.enqueue(new MockResponse()
                .setHeadersDelay(700, TimeUnit.MILLISECONDS)
                .setBody("too-slow"));

        ForestConfiguration config = newConfig();
        AtomicReference<ForestRequest<?>> redirectedRef = new AtomicReference<>();
        ForestResponse<String> resp = config.get("http://127.0.0.1:" + server.getPort() + "/start")
                .autoRedirects(true)
                .connectTimeout(180)
                .readTimeout(180)
                .onRedirection((redirectReq, prevReq, prevRes) -> redirectedRef.set(redirectReq))
                .execute(ForestResponse.class);

        assertThat(redirectedRef.get()).isNotNull();
        assertThat(redirectedRef.get().getConnectTimeout()).isEqualTo(180);
        assertThat(redirectedRef.get().getReadTimeout()).isEqualTo(180);
        assertThat(resp.isTimeout()).isTrue();
    }

    @Test
    public void testNegativeAndZeroTimeoutsAreNormalizedConsistently() {
        ForestConfiguration config = newConfig();
        config.setTimeout(-1);
        config.setConnectTimeout(-1);
        config.setReadTimeout(-1);

        // 1. 全局与请求均为 -1 时双后端均不抛 IllegalArgumentException，回落 3000ms 安全默认值
        server.enqueue(new MockResponse().setResponseCode(200).setBody("neg-ok"));
        ForestRequest<?> req = config.get("http://127.0.0.1:" + server.getPort() + "/neg")
                .setTimeout(-1)
                .connectTimeout(-1)
                .readTimeout(-1);
        assertThat(req.resolveConnectTimeout()).isEqualTo(3000);
        assertThat(req.resolveReadTimeout()).isEqualTo(3000);
        assertThat(req.executeAsString()).isEqualTo("neg-ok");

        // 2. readTimeout = 0 表示无限读超时，即使默认全局 timeout 很短（150ms）也不应提前超时
        ForestConfiguration shortConfig = newConfig();
        shortConfig.setTimeout(150);
        server.enqueue(new MockResponse()
                .setHeadersDelay(350, TimeUnit.MILLISECONDS)
                .setBody("infinite-read-ok"));
        String zeroRes = shortConfig.get("http://127.0.0.1:" + server.getPort() + "/zero-read")
                .readTimeout(0)
                .executeAsString();
        assertThat(zeroRes).isEqualTo("infinite-read-ok");
    }

    @Test
    public void testAsymmetricTlsAndProxyConnectHandshakeTimeoutAndPoolRecovery() throws Exception {
        // 启动永不回应数据的哑 ServerSocket，分别模拟 TLS 握手卡死与无自定义头普通 HTTP 代理 CONNECT 卡死
        try (ServerSocket silentServer = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            Thread acceptor = new Thread(() -> {
                while (!silentServer.isClosed()) {
                    try {
                        Socket accepted = silentServer.accept();
                        // 故意保持连接不发送任何字节，直至测试关闭
                        accepted.setSoTimeout(5000);
                    } catch (Exception ignored) {
                        break;
                    }
                }
            });
            acceptor.setDaemon(true);
            acceptor.start();

            ForestConfiguration config = newConfig();

            // 1. 非对称超时（connectTimeout=3000, readTimeout=200）：双后端 TLS 握手均应按 ~200ms 快速超时
            long t0 = System.nanoTime();
            ForestResponse<String> tlsResp = config.get("https://127.0.0.1:" + silentServer.getLocalPort() + "/tls-hang")
                    .connectTimeout(3000)
                    .readTimeout(200)
                    .execute(ForestResponse.class);
            long tlsElapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
            assertThat(tlsResp.isTimeout()).isTrue();
            assertThat(tlsElapsed).isLessThan(2000L);

            // 2. 无自定义头的普通 HTTP 代理 CONNECT 卡死：双后端均应按 ~200ms 快速超时
            long t1 = System.nanoTime();
            ForestResponse<String> proxyResp = config.get("https://target.invalid:8443/proxy-hang")
                    .proxy(ForestProxy.http("127.0.0.1", silentServer.getLocalPort()))
                    .connectTimeout(3000)
                    .readTimeout(200)
                    .execute(ForestResponse.class);
            long proxyElapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t1);
            assertThat(proxyResp.isTimeout()).isTrue();
            assertThat(proxyElapsed).isLessThan(2000L);

            // 3. HttpClient 特有契约：readTimeout=0（无限读）+ connectTimeout=200 时握手不挂死，且同池复用连接恢复为 0
            if (HttpclientBackend.NAME.equals(backendName)) {
                long t2 = System.nanoTime();
                ForestResponse<String> zeroReadHandshakeResp = config
                        .get("https://127.0.0.1:" + silentServer.getLocalPort() + "/tls-zero-read")
                        .connectTimeout(200)
                        .readTimeout(0)
                        .execute(ForestResponse.class);
                long zeroReadElapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t2);
                assertThat(zeroReadHandshakeResp.isTimeout()).isTrue();
                assertThat(zeroReadElapsed).isLessThan(2000L);
            }

            // 4. 握手超时失败后，同连接池再次发起短超时请求 + 复用连接走 readTimeout=0 慢请求均正常成功
            server.enqueue(new MockResponse().setResponseCode(200).setBody("fast-ok"));
            server.enqueue(new MockResponse()
                    .setHeadersDelay(320, TimeUnit.MILLISECONDS)
                    .setResponseCode(200)
                    .setBody("reused-zero-ok"));

            String fast = config.get("http://127.0.0.1:" + server.getPort() + "/pool-reuse")
                    .connectTimeout(1000)
                    .readTimeout(150)
                    .executeAsString();
            assertThat(fast).isEqualTo("fast-ok");

            String reusedSlow = config.get("http://127.0.0.1:" + server.getPort() + "/pool-reuse")
                    .connectTimeout(1000)
                    .readTimeout(0)
                    .executeAsString();
            assertThat(reusedSlow).isEqualTo("reused-zero-ok");
        }
    }

    @Test
    public void testSseClientKeyIncludesEffectiveWriteTimeout() {
        ForestConfiguration config = newConfig();
        ForestRequest<?> sse1 = config.get("http://127.0.0.1:" + server.getPort() + "/sse")
                .connectTimeout(1000)
                .readTimeout(2000);
        sse1.sse();
        ForestRequest<?> sse2 = config.get("http://127.0.0.1:" + server.getPort() + "/sse")
                .connectTimeout(1000)
                .readTimeout(9000);
        sse2.sse();

        assertThat(sse1.clientKey()).contains("-sse-2000");
        assertThat(sse2.clientKey()).contains("-sse-9000");
        assertThat(sse1.clientKey()).isNotEqualTo(sse2.clientKey());
    }
}
