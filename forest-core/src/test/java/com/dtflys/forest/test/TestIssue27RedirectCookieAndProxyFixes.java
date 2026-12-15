package com.dtflys.forest.test;

import com.dtflys.forest.backend.httpclient.HttpclientBackend;
import com.dtflys.forest.backend.okhttp3.OkHttp3Backend;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.http.ForestCookie;
import com.dtflys.forest.http.ForestProxy;
import com.dtflys.forest.http.ForestResponse;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #27 离线回归测试：重定向 Cookie 克隆/保存/跨源隔离、多跳相对路径与仅查询参数重定向、ForestProxy 自定义 Header
 */
@RunWith(Parameterized.class)
public class TestIssue27RedirectCookieAndProxyFixes {

    @Rule
    public MockWebServer server = new MockWebServer();

    @Rule
    public MockWebServer secondServer = new MockWebServer();

    private final String backendName;

    public TestIssue27RedirectCookieAndProxyFixes(String backendName) {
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

    @Test
    public void testSameHostRedirectPreservesAddedCookieWithoutNullOrDuplicate() throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(302)
                .setHeader("Location", "/target"));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("ok-cookie"));

        ForestConfiguration config = newConfig();
        String result = config.get("http://127.0.0.1:" + server.getPort() + "/start")
                .autoRedirects(true)
                .addCookie("sid", "abc123")
                .executeAsString();

        assertThat(result).isEqualTo("ok-cookie");
        RecordedRequest req1 = server.takeRequest(5, TimeUnit.SECONDS);
        RecordedRequest req2 = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(req1.getHeader("Cookie")).contains("sid=abc123");
        List<String> cookieHeaders = req2.getHeaders().values("Cookie");
        assertThat(cookieHeaders).hasSize(1);
        assertThat(cookieHeaders.get(0)).isEqualTo("sid=abc123");
    }

    @Test
    public void testAutoRedirectSavesAndLoadsSetCookieOnIpHost() throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(302)
                .setHeader("Set-Cookie", "session=ip999; Path=/")
                .setHeader("Location", "/after-login"));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("logged-in"));

        ForestConfiguration config = newConfig();
        config.setAutoCookieSaveAndLoadEnabled(true);
        String result = config.get("http://127.0.0.1:" + server.getPort() + "/login")
                .autoRedirects(true)
                .executeAsString();

        assertThat(result).isEqualTo("logged-in");
        server.takeRequest(5, TimeUnit.SECONDS);
        RecordedRequest hop2 = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(hop2.getPath()).isEqualTo("/after-login");
        assertThat(hop2.getHeader("Cookie")).contains("session=ip999");
    }

    @Test
    public void testCrossHostCookieIsolationAndSameHostDifferentPortPreservation() throws Exception {
        ForestConfiguration config = newConfig();

        // 1. 跨主机重定向（127.0.0.1 -> localhost）：无 domain 手加 Cookie 不应泄漏到异域
        server.enqueue(new MockResponse()
                .setResponseCode(302)
                .setHeader("Location", "http://localhost:" + secondServer.getPort() + "/other"));
        secondServer.enqueue(new MockResponse().setResponseCode(200).setBody("cross-ok"));

        String crossResult = config.get("http://127.0.0.1:" + server.getPort() + "/origin")
                .autoRedirects(true)
                .addCookie("secret", "top-secret")
                .executeAsString();
        assertThat(crossResult).isEqualTo("cross-ok");
        server.takeRequest(5, TimeUnit.SECONDS);
        RecordedRequest crossReq = secondServer.takeRequest(5, TimeUnit.SECONDS);
        assertThat(crossReq.getHeader("Cookie")).isNull();

        // 2. 同主机不同端口（127.0.0.1:p1 -> 127.0.0.1:p2）：按 RFC 6265 属于同主机，应保留
        server.enqueue(new MockResponse()
                .setResponseCode(302)
                .setHeader("Location", "http://127.0.0.1:" + secondServer.getPort() + "/same-host"));
        secondServer.enqueue(new MockResponse().setResponseCode(200).setBody("same-host-ok"));

        String sameHostResult = config.get("http://127.0.0.1:" + server.getPort() + "/origin2")
                .autoRedirects(true)
                .addCookie("token", "keep-me")
                .executeAsString();
        assertThat(sameHostResult).isEqualTo("same-host-ok");
        server.takeRequest(5, TimeUnit.SECONDS);
        RecordedRequest sameHostReq = secondServer.takeRequest(5, TimeUnit.SECONDS);
        assertThat(sameHostReq.getHeader("Cookie")).contains("token=keep-me");

        // 3. hostOnly 严格主机匹配校验（不泄漏到子域）
        ForestCookie hostOnlyCookie = new ForestCookie(
                "ho", "v", new Date(), Duration.ofMinutes(10),
                "example.com", "/", false, false, true, true);
        assertThat(hostOnlyCookie.matchDomain("example.com")).isTrue();
        assertThat(hostOnlyCookie.matchDomain("sub.example.com")).isFalse();

        ForestCookie domainCookie = new ForestCookie(
                "dm", "v", new Date(), Duration.ofMinutes(10),
                "example.com", "/", false, false, false, true);
        assertThat(domainCookie.matchDomain("example.com")).isTrue();
        assertThat(domainCookie.matchDomain("sub.example.com")).isTrue();
    }

    @Test
    public void testMultiHopRelativeAndQueryOnlyRedirectsPreservePortAndPath() throws Exception {
        ForestConfiguration config = newConfig();

        // 1. 仅查询参数重定向（RFC 3986）：/api/items?old=1 -> ?page=2 必须保留 /api/items 路径
        server.enqueue(new MockResponse()
                .setResponseCode(302)
                .setHeader("Location", "?page=2"));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("query-ok"));

        String queryRes = config.get("http://127.0.0.1:" + server.getPort() + "/api/items?old=1")
                .autoRedirects(true)
                .addCookie("c1", "v1")
                .executeAsString();
        assertThat(queryRes).isEqualTo("query-ok");
        server.takeRequest(5, TimeUnit.SECONDS);
        RecordedRequest queryHop2 = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(queryHop2.getPath()).isEqualTo("/api/items?page=2");
        assertThat(queryHop2.getHeader("Cookie")).contains("c1=v1");

        // 2. 两跳相对路径重定向：/hop1 -> /hop2 -> /final，均保持非默认端口与 Cookie
        server.enqueue(new MockResponse().setResponseCode(302).setHeader("Location", "/hop2"));
        server.enqueue(new MockResponse().setResponseCode(302).setHeader("Location", "/final"));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("multi-hop-ok"));

        String multiRes = config.get("http://127.0.0.1:" + server.getPort() + "/hop1")
                .autoRedirects(true)
                .addCookie("hop", "yes")
                .executeAsString();
        assertThat(multiRes).isEqualTo("multi-hop-ok");
        server.takeRequest(5, TimeUnit.SECONDS);
        RecordedRequest hop2 = server.takeRequest(5, TimeUnit.SECONDS);
        RecordedRequest hop3 = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(hop2.getPath()).isEqualTo("/hop2");
        assertThat(hop3.getPath()).isEqualTo("/final");
        assertThat(hop3.getHeader("Cookie")).contains("hop=yes");
    }

    @Test
    public void testHttpProxyCustomHeadersWithoutUsernameAnd407Guard() throws Exception {
        ForestConfiguration config = newConfig();

        // 1. 无用户名仅自定义代理头（普通 HTTP 代理直连，不返 407）：双后端不抛 IllegalArgumentException 且代理收到自定义头
        server.enqueue(new MockResponse().setResponseCode(200).setBody("via-proxy-ok"));
        ForestProxy headerOnlyProxy = ForestProxy.http("127.0.0.1", server.getPort())
                .addHeader("X-Proxy-Token", "tok-123");
        String resp1 = config.get("http://example.invalid/resource")
                .proxy(headerOnlyProxy)
                .executeAsString();
        assertThat(resp1).isEqualTo("via-proxy-ok");
        RecordedRequest proxiedReq1 = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(proxiedReq1.getHeader("X-Proxy-Token")).isEqualTo("tok-123");

        // 2. 代理返回 407 质询后带账号密码 + 自定义头重试成功，且保留 User-Agent
        server.enqueue(new MockResponse()
                .setResponseCode(407)
                .setHeader("Proxy-Authenticate", "Basic realm=\"proxy\""));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("auth-proxy-ok"));
        ForestProxy authProxy = ForestProxy.http("127.0.0.1", server.getPort())
                .username("alice")
                .password("s3cr3t")
                .addHeader("X-Proxy-Channel", "ch-7");
        String resp2 = config.get("http://example.invalid/auth-resource")
                .addHeader("User-Agent", "ForestCustomUA/1.9")
                .proxy(authProxy)
                .executeAsString();
        assertThat(resp2).isEqualTo("auth-proxy-ok");
        server.takeRequest(5, TimeUnit.SECONDS);
        RecordedRequest authedReq = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(authedReq.getHeader("Proxy-Authorization")).startsWith("Basic ");
        assertThat(authedReq.getHeader("X-Proxy-Channel")).isEqualTo("ch-7");
        assertThat(authedReq.getHeader("User-Agent")).isEqualTo("ForestCustomUA/1.9");

        // 3. 持续返回 407 时终止重试，不陷入无限循环
        for (int i = 0; i < 6; i++) {
            server.enqueue(new MockResponse()
                    .setResponseCode(407)
                    .setHeader("Proxy-Authenticate", "Basic realm=\"proxy\""));
        }
        ForestResponse<String> resp407 = config.get("http://example.invalid/always-407")
                .proxy(ForestProxy.http("127.0.0.1", server.getPort()).username("bad").password("bad"))
                .execute(ForestResponse.class);
        assertThat(resp407.getStatusCode()).isEqualTo(407);
    }

    @Test
    public void testHttpsConnectTunnelReceivesProxyCustomHeadersWithoutUsername() throws Exception {
        AtomicReference<String> capturedConnectBlock = new AtomicReference<>("");
        CountDownLatch capturedLatch = new CountDownLatch(1);
        try (ServerSocket fakeProxy = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            Thread proxyThread = new Thread(() -> {
                try (Socket client = fakeProxy.accept()) {
                    client.setSoTimeout(3000);
                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(client.getInputStream(), StandardCharsets.ISO_8859_1));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null && !line.isEmpty()) {
                        sb.append(line).append('\n');
                    }
                    capturedConnectBlock.set(sb.toString());
                    capturedLatch.countDown();
                    OutputStream out = client.getOutputStream();
                    out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                            .getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                } catch (Exception ignored) {
                }
            });
            proxyThread.setDaemon(true);
            proxyThread.start();

            ForestConfiguration config = newConfig();
            ForestProxy connectProxy = ForestProxy.http("127.0.0.1", fakeProxy.getLocalPort())
                    .addHeader("X-Tunnel-Header", "tunnel-ok-99");
            config.get("https://target.invalid:8443/secure")
                    .connectTimeout(2000)
                    .readTimeout(2000)
                    .proxy(connectProxy)
                    .execute(ForestResponse.class);

            assertThat(capturedLatch.await(5, TimeUnit.SECONDS)).isTrue();
            String connectHeaders = capturedConnectBlock.get();
            assertThat(connectHeaders).startsWith("CONNECT target.invalid:8443");
            assertThat(connectHeaders).containsIgnoringCase("X-Tunnel-Header: tunnel-ok-99");
        }
    }
}
