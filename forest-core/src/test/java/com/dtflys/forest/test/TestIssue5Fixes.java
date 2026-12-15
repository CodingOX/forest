package com.dtflys.forest.test;

import com.dtflys.forest.backend.ContentType;
import com.dtflys.forest.backend.httpclient.HttpclientBackend;
import com.dtflys.forest.backend.okhttp3.OkHttp3Backend;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestAddress;
import com.dtflys.forest.http.ForestCookie;
import com.dtflys.forest.http.ForestCookies;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.http.ForestURL;
import com.dtflys.forest.utils.URLUtils;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #5 回归测试：ContentType subtype（#254）、Cookie 边界处理（#245）与 IPv6 支持（#256）
 */
@RunWith(Parameterized.class)
public class TestIssue5Fixes {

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

    public TestIssue5Fixes(String backendName) {
        this.backendName = backendName;
    }

    private ForestConfiguration createConfig() {
        ForestConfiguration config = ForestConfiguration.createConfiguration();
        config.setBackendName(backendName);
        config.setCacheEnabled(false);
        config.setRetryCount(0);
        return config;
    }

    // ==================== ContentType (#254) ====================

    @Test
    public void testContentTypeGetSubTypeAndMultiParameters() {
        ContentType ct1 = new ContentType("application/json; charset=UTF-8", StandardCharsets.UTF_8);
        assertThat(ct1.getType()).isEqualTo("application");
        assertThat(ct1.getSubType()).isEqualTo("json");
        assertThat(ct1.getRawCharset()).isEqualTo("UTF-8");
        assertThat(ct1.getCharset()).isEqualTo(StandardCharsets.UTF_8);

        // 多参数场景：charset 位于第二个参数，验证循环按 group[i] 而非 group[1] 解析
        ContentType ct2 = new ContentType("application/vnd.api+json; version=1; charset=GBK", StandardCharsets.UTF_8);
        assertThat(ct2.getType()).isEqualTo("application");
        assertThat(ct2.getSubType()).isEqualTo("vnd.api+json");
        assertThat(ct2.isJson()).isTrue();
        assertThat(ct2.getCharset().name()).isEqualTo("GBK");
        assertThat(ct2.getRawCharset()).isEqualTo("GBK");

        ContentType ct3 = new ContentType("text", "event-stream");
        assertThat(ct3.getType()).isEqualTo("text");
        assertThat(ct3.getSubType()).isEqualTo("event-stream");
        assertThat(ct3.isStream()).isTrue();

        ContentType ctNull = new ContentType((String) null, StandardCharsets.UTF_8);
        assertThat(ctNull.isEmpty()).isTrue();
        assertThat(ctNull.getSubType()).isNull();
    }

    @Test
    public void testResponseContentTypeSubTypeAcrossBackends() {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/problem+json; version=2; charset=UTF-8")
                .setBody("{\"ok\":true}"));

        ForestResponse<String> response = createConfig()
                .get("http://localhost:" + server.getPort() + "/ct")
                .execute(ForestResponse.class);

        assertThat(response.getContentType()).isNotNull();
        assertThat(response.getContentType().getType()).isEqualTo("application");
        assertThat(response.getContentType().getSubType()).isEqualTo("problem+json");
        assertThat(response.getContentType().isJson()).isTrue();
    }

    @Test
    public void testContentTypeInvalidLaterCharsetFallsBackToDefault() {
        // 靠后位置出现非法或 JVM 不支持的 charset 时，应回退 defaultCharset 而不中断响应解析
        ContentType ct = new ContentType("text/html; foo=bar; charset=bogus-xyz-999", StandardCharsets.UTF_8);
        assertThat(ct.getType()).isEqualTo("text");
        assertThat(ct.getSubType()).isEqualTo("html");
        assertThat(ct.getCharset()).isEqualTo(StandardCharsets.UTF_8);
        assertThat(ct.isHasDefinedCharset()).isTrue();
    }

    // ==================== Cookie (#245) ====================

    @Test
    public void testCookieHeaderWithJSessionIdAndSetCookieAttributes() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

        // 直接将上游 Set-Cookie 原文传入 Cookie 头，不应再因 Path/Domain/Max-Age/SameSite 抛出 Cookie name is invalid
        String rawSetCookieStyle = "JSESSIONID=ABC123456; Path=/; Domain=localhost; Max-Age=3600; Secure; HttpOnly; SameSite=Lax; token=xyz";
        ForestResponse<String> res = createConfig()
                .get("http://localhost:" + server.getPort() + "/session")
                .addHeader("Cookie", rawSetCookieStyle)
                .execute(ForestResponse.class);

        assertThat(res.getStatusCode()).isEqualTo(200);
        RecordedRequest recorded = server.takeRequest();
        assertThat(recorded.getHeader("Cookie")).isEqualTo("JSESSIONID=ABC123456; token=xyz");
    }

    @Test
    public void testCookieHeaderOnRootUrlWithoutTrailingSlash() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

        // 无末尾斜杠的根 URL（path=""）调用 addHeader("Cookie", ...) 不能被 matchPath("/", "") 静默丢弃
        ForestResponse<String> res = createConfig()
                .get("http://localhost:" + server.getPort())
                .addHeader("Cookie", "JSESSIONID=ROOT999")
                .execute(ForestResponse.class);

        assertThat(res.getStatusCode()).isEqualTo(200);
        RecordedRequest recorded = server.takeRequest();
        assertThat(recorded.getHeader("Cookie")).isEqualTo("JSESSIONID=ROOT999");
    }

    @Test
    public void testCookieHeaderPutAndSetHeaderReplaceCorrectly() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

        ForestRequest<?> req = createConfig()
                .get("http://localhost:" + server.getPort() + "/replace");
        req.getHeaders().put("Cookie", "JSESSIONID=OLD; foo=bar");
        req.getHeaders().setHeader("Cookie", "JSESSIONID=NEW; Path=/; HttpOnly");
        req.execute(ForestResponse.class);

        RecordedRequest recorded = server.takeRequest();
        assertThat(recorded.getHeader("Cookie")).isEqualTo("JSESSIONID=NEW");
    }

    @Test
    public void testLegitimateCookiesWithReservedAttributeNamesAndClearHeaderReset() throws Exception {
        // 常规 Cookie 头中名为 path/version/domain/comment 的合法业务 Cookie 不得被误删
        ForestCookies cookies1 = ForestCookies.parse("path=abc; JSESSIONID=1");
        assertThat(cookies1.size()).isEqualTo(2);
        assertThat(cookies1.allCookies().get(0).getName()).isEqualTo("path");
        assertThat(cookies1.allCookies().get(0).getValue()).isEqualTo("abc");
        assertThat(cookies1.allCookies().get(1).getName()).isEqualTo("JSESSIONID");

        ForestCookies cookies2 = ForestCookies.parse("JSESSIONID=1; version=2; domain=foo; comment=bar");
        assertThat(cookies2.size()).isEqualTo(4);

        // 单个含非法非 ASCII 名称的 Cookie 片段应跳过，而非导致整条 Cookie 头解析抛异常
        ForestCookies cookies3 = ForestCookies.parse("JSESSIONID=1; 名=2; token=ok");
        assertThat(cookies3.size()).isEqualTo(2);
        assertThat(cookies3.allCookies().get(0).getName()).isEqualTo("JSESSIONID");
        assertThat(cookies3.allCookies().get(1).getName()).isEqualTo("token");

        // ForestHeaderMap.clear() 后再 addCookie 不得写入已脱离列表的孤儿 cookieHeader
        server.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));
        ForestRequest<?> req = createConfig()
                .get("http://localhost:" + server.getPort() + "/clear-cookie")
                .addHeader("Cookie", "OLD=1");
        req.getHeaders().clear();
        req.addCookie(new ForestCookie("FRESH", "2"));
        req.execute(ForestResponse.class);
        RecordedRequest recorded = server.takeRequest();
        assertThat(recorded.getHeader("Cookie")).isEqualTo("FRESH=2");
    }

    @Test
    public void testCookieMaxAgeZeroAndPastExpiresMarkExpiredImmediately() {
        long now = System.currentTimeMillis();
        ForestCookie cZero = ForestCookie.parse("http://example.com/", now, "JSESSIONID=gone; Max-Age=0; Path=/");
        assertThat(cZero).isNotNull();
        assertThat(cZero.isPersistent()).isTrue();
        assertThat(cZero.getMaxAgeAsSeconds()).isEqualTo(0);
        assertThat(cZero.isExpired(now)).isTrue();
        assertThat(cZero.isExpired(new Date(now))).isTrue();

        ForestCookie cNeg = ForestCookie.parse("http://example.com/", now, "JSESSIONID=gone; Max-Age=-10; Path=/");
        assertThat(cNeg).isNotNull();
        assertThat(cNeg.isExpired(now)).isTrue();

        ForestCookie cPast = ForestCookie.parse("http://example.com/", now, "JSESSIONID=gone; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/");
        assertThat(cPast).isNotNull();
        assertThat(cPast.isPersistent()).isTrue();
        assertThat(cPast.isExpired(now)).isTrue();
    }

    @Test
    public void testCookieParsingEdgeCasesAndConcurrency() throws Exception {
        // 大小写域名匹配、空 Domain 容错、$ 前缀 Cookie、畸形 Max-Age/Version 不崩
        ForestCookie c1 = ForestCookie.parse("http://EXAMPLE.COM/api", "JSESSIONID=AAA; Path=/; HttpOnly; Domain=example.com");
        assertThat(c1).isNotNull();
        assertThat(c1.getName()).isEqualTo("JSESSIONID");
        assertThat(c1.getValue()).isEqualTo("AAA");

        ForestCookie c2 = ForestCookie.parse("http://localhost:8080/", "JSESSIONID=BBB; Domain=; Max-Age=bad; Version=abc; SameSite=Strict");
        assertThat(c2).isNotNull();
        assertThat(c2.getName()).isEqualTo("JSESSIONID");
        assertThat(c2.getDomain()).isEqualTo("localhost");

        ForestCookie c3 = ForestCookie.parse("http://localhost:8080/", "$session=CCC; Path=/");
        assertThat(c3).isNotNull();
        assertThat(c3.getName()).isEqualTo("$session");
        assertThat(c3.getValue()).isEqualTo("CCC");

        // 仅含属性的畸形 Set-Cookie 仍返回 null
        ForestCookie malformed = ForestCookie.parse("http://localhost:8080/", "Path=/; Max-Age=3600");
        assertThat(malformed).isNull();

        // ForestCookies.parse 不应误抛异常
        ForestCookies parsed = ForestCookies.parse("JSESSIONID=DDD; Path=/; HttpOnly; SameSite=None");
        assertThat(parsed.size()).isEqualTo(1);
        assertThat(parsed.allCookies().get(0).getName()).isEqualTo("JSESSIONID");

        // equals 在 domain 为 null 时不抛 NPE
        assertThat(new ForestCookie("JSESSIONID", "1")).isEqualTo(new ForestCookie("JSESSIONID", "2"));

        // 并发解析 Expires 验证 SimpleDateFormat 线程安全
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Callable<ForestCookie>> tasks = new ArrayList<>();
            for (int i = 0; i < 48; i++) {
                tasks.add(() -> ForestCookie.parse("http://localhost/", "JSESSIONID=CONC; Expires=Thu, 01 Jan 2099 00:00:00 GMT; Path=/"));
            }
            for (Future<ForestCookie> f : pool.invokeAll(tasks)) {
                ForestCookie c = f.get();
                assertThat(c).isNotNull();
                assertThat(c.isPersistent()).isTrue();
                assertThat(c.getMaxAge()).isNotNull();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ==================== IPv6 (#256) ====================

    @Test
    public void testIPv6UrlParsingAndFormatting() {
        ForestURL url1 = ForestURL.parse("http://[::1]:8080/api/v1?k=v#frag");
        assertThat(url1.getScheme()).isEqualTo("http");
        assertThat(url1.getHost()).isEqualTo("[::1]");
        assertThat(url1.getPort()).isEqualTo(8080);
        assertThat(url1.getPath()).isEqualTo("/api/v1");
        assertThat(url1.getQuery().get("k")).isEqualTo("v");
        assertThat(url1.getRef()).isEqualTo("frag");
        assertThat(url1.toURLString()).isEqualTo("http://[::1]:8080/api/v1");
        assertThat(url1.toJavaURL().getHost()).isEqualTo("[::1]");
        assertThat(url1.toURI().getPort()).isEqualTo(8080);

        // 无端口 IPv6 保留方括号
        ForestURL url2 = ForestURL.parse("http://[::1]/hello");
        assertThat(url2.getHost()).isEqualTo("[::1]");
        assertThat(url2.getPort()).isEqualTo(80);
        assertThat(url2.toURLString()).isEqualTo("http://[::1]/hello");

        // 完整 IPv6 + https
        ForestURL url3 = ForestURL.parse("https://[2001:db8:85a3::8a2e:370:7334]:8443/data");
        assertThat(url3.getScheme()).isEqualTo("https");
        assertThat(url3.getHost()).isEqualTo("[2001:db8:85a3::8a2e:370:7334]");
        assertThat(url3.getPort()).isEqualTo(8443);
        assertThat(url3.toURLString()).isEqualTo("https://[2001:db8:85a3::8a2e:370:7334]:8443/data");

        // 带纯数字密码的 userInfo + IPv6
        ForestURL url4 = ForestURL.parse("http://admin:123456@[::1]:9090/secure");
        assertThat(url4.getUserInfo()).isEqualTo("admin:123456");
        assertThat(url4.getHost()).isEqualTo("[::1]");
        assertThat(url4.getPort()).isEqualTo(9090);
        assertThat(url4.getPath()).isEqualTo("/secure");
        assertThat(url4.toURLString()).isEqualTo("http://admin:123456@[::1]:9090/secure");

        // 无协议 IPv6 形式
        ForestURL url5 = ForestURL.parse("[::1]:8080");
        assertThat(url5.getHost()).isEqualTo("[::1]");
        assertThat(url5.getPort()).isEqualTo(8080);
        assertThat(url5.toURLString()).isEqualTo("http://[::1]:8080");

        ForestURL url6 = ForestURL.parse("[::1]:8080/items");
        assertThat(url6.getHost()).isEqualTo("[::1]");
        assertThat(url6.getPort()).isEqualTo(8080);
        assertThat(url6.getPath()).isEqualTo("/items");
        assertThat(url6.toURLString()).isEqualTo("http://[::1]:8080/items");

        ForestURL url7 = ForestURL.parse("[::1]/items");
        assertThat(url7.getHost()).isEqualTo("[::1]");
        assertThat(url7.getPath()).isEqualTo("/items");
        assertThat(url7.toURLString()).isEqualTo("http://[::1]/items");

        // URLUtils 辅助判断
        assertThat(URLUtils.isValidIPv6Address("::1")).isTrue();
        assertThat(URLUtils.isValidIPv6Address("[::1]")).isTrue();
        assertThat(URLUtils.isValidIPv6Address("2001:db8::1")).isTrue();
        assertThat(URLUtils.isValidIPv6Address("localhost")).isFalse();
        assertThat(URLUtils.isValidIPv6Address("example.com:8080")).isFalse();
        assertThat(URLUtils.formatHostForAuthority("::1")).isEqualTo("[::1]");
        assertThat(URLUtils.formatHostForAuthority("[::1]")).isEqualTo("[::1]");
        assertThat(URLUtils.formatHostForAuthority("localhost")).isEqualTo("localhost");
    }

    @Test
    public void testIPv6DynamicTemplatesAndHostSetters() {
        ForestConfiguration config = createConfig();

        ForestRequest<?> req1 = config.get("http://[::1]:{port}/test").var("port", 8080);
        assertThat(req1.urlString()).isEqualTo("http://[::1]:8080/test");

        ForestRequest<?> req2 = config.get("http://[{host}]:{port}/test?a=1")
                .var("host", "::1")
                .var("port", 8080);
        assertThat(req2.urlString()).isEqualTo("http://[::1]:8080/test");
        assertThat(req2.getQuery("a")).isEqualTo("1");

        // 变量直接传裸 IPv6 地址（无方括号）
        ForestRequest<?> req3 = config.get("http://{host}:{port}/test")
                .var("host", "::1")
                .var("port", 8080);
        assertThat(req3.urlString()).isEqualTo("http://[::1]:8080/test");

        // 链式 .host("::1") 与 ForestAddress("::1", 8080) 自动补齐方括号
        ForestRequest<?> req4 = config.get("/ping").host("::1").port(8080);
        assertThat(req4.urlString()).isEqualTo("http://[::1]:8080/ping");

        ForestRequest<?> req5 = config.get("/ping").address(new ForestAddress("http", "::1", 8080, "/v1"));
        assertThat(req5.urlString()).isEqualTo("http://[::1]:8080/v1/ping");

        // basePath 传入 IPv6 完整 URL
        ForestRequest<?> req6 = config.get("/users").basePath("http://[::1]:8080/api");
        assertThat(req6.urlString()).isEqualTo("http://[::1]:8080/api/users");

        // 不同入口构造的同一 IPv6 地址应规范化为统一的 [::1] host 表示，共享同一 ForestRoute
        assertThat(req1.url().getHost()).isEqualTo("[::1]");
        assertThat(req4.url().getHost()).isEqualTo("[::1]");
        assertThat(req5.url().getHost()).isEqualTo("[::1]");
        assertThat(req4.url().getRoute()).isSameAs(req1.url().getRoute());
        assertThat(req5.url().getRoute()).isSameAs(req1.url().getRoute());

        // 未闭合 IPv6 方括号应抛出 ForestRuntimeException，而非静默接受
        assertThatThrownBy(() -> ForestURL.parse("http://[::1:8080/x"))
                .isInstanceOf(ForestRuntimeException.class);

        // 无协议 IPv6 非法端口应与普通无协议路径一致退回路径处理，不得抛出未捕获 NumberFormatException
        ForestURL invalidPortUrl = ForestURL.parse("[::1]:abc");
        assertThat(invalidPortUrl.getHost()).isNull();
        assertThat(invalidPortUrl.getPath()).contains("[::1]:abc");
    }

    @Test
    public void testRealHttpRequestOverIPv6Loopback() throws Exception {
        MockWebServer ipv6Server = new MockWebServer();
        try {
            try {
                ipv6Server.start(InetAddress.getByName("::1"), 0);
            } catch (Exception e) {
                Assume.assumeNoException("当前环境未启用 IPv6 loopback (::1)，跳过实网回环测试", e);
            }

            ipv6Server.enqueue(new MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json; charset=UTF-8")
                    .addHeader("Set-Cookie", "JSESSIONID=IPV6_OK; Path=/; HttpOnly")
                    .setBody("{\"ipv6\":true}"));

            int port = ipv6Server.getPort();
            ForestResponse<String> response = createConfig()
                    .get("http://[::1]:" + port + "/ipv6-check?mode=test")
                    .execute(ForestResponse.class);

            assertThat(response.getStatusCode()).isEqualTo(200);
            assertThat(response.getContent()).isEqualTo("{\"ipv6\":true}");
            assertThat(response.getContentType().getSubType()).isEqualTo("json");
            assertThat(response.getCookie("JSESSIONID")).isNotNull();
            assertThat(response.getCookie("JSESSIONID").getValue()).isEqualTo("IPV6_OK");

            RecordedRequest recorded = ipv6Server.takeRequest();
            assertThat(recorded.getPath()).isEqualTo("/ipv6-check?mode=test");
        } finally {
            ipv6Server.shutdown();
        }
    }
}
