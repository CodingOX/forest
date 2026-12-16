package com.dtflys.forest.test;

import com.dtflys.forest.annotation.Get;
import com.dtflys.forest.annotation.Var;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.http.ForestCookie;
import com.dtflys.forest.http.ForestCookies;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.http.ForestURL;
import com.dtflys.forest.http.cookie.ForestCookieStorage;
import com.dtflys.forest.utils.TypeReference;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #39 离线回归单测（覆盖 httpclient 与 okhttp3 双后端）：
 * 1. 存量仅实现旧单参或旧 2 参接口的 ForestCookieStorage 零破坏兼容，包括空/非空集合下的 cookies.strict(false) 保留；
 * 2. 仅覆写新 load(ForestRequest, ForestURL) + save(ForestRequest, ForestCookies) 的实现（未覆写 3 参）正常工作；
 * 3. JDK 动态代理与子接口重声明默认方法不误判；
 * 4. request == null 回退安全性；
 * 5. 同域名多用户按 ForestRequest attachment 隔离 Cookie（同步 + CompletableFuture 异步跨线程 + 302 重定向 + 401 错误响应 Set-Cookie）。
 */
@RunWith(Parameterized.class)
public class TestIssue39CookieStorageFixes {

    private final String backendName;

    @Rule
    public MockWebServer server = new MockWebServer();

    public interface AutoCookieApi {
        @Get("http://127.0.0.1:{port}/login?user={user}")
        ForestResponse<String> login(@Var("port") int port, @Var("user") String user);

        @Get("http://127.0.0.1:{port}/whoami")
        ForestResponse<String> whoami(@Var("port") int port);

        @Get("http://127.0.0.1:{port}/redirect-start")
        ForestResponse<String> redirectFlow(@Var("port") int port);

        @Get("http://127.0.0.1:{port}/auth-error")
        ForestResponse<String> authError(@Var("port") int port);
    }

    public interface SubCookieStorageInterface extends ForestCookieStorage {
        @Override
        default ForestCookies load(ForestRequest request, ForestURL url) {
            ForestCookies cookies = new ForestCookies();
            String tenant = request != null ? (String) request.getAttachment("tenant") : null;
            if (tenant != null) {
                cookies.addCookie(new ForestCookie("SUB_TENANT", tenant));
            }
            return cookies;
        }
    }

    public TestIssue39CookieStorageFixes(String backendName) {
        this.backendName = backendName;
    }

    @Parameterized.Parameters(name = "{index} : backend={0}")
    public static Collection<Object[]> backends() {
        return Arrays.asList(new Object[][]{
                {"httpclient"},
                {"okhttp3"}
        });
    }

    private ForestConfiguration newConfig(ForestCookieStorage storage) {
        ForestConfiguration configuration = ForestConfiguration.createConfiguration();
        configuration.setCacheEnabled(false);
        configuration.setBackendName(backendName);
        configuration.setAutoCookieSaveAndLoadEnabled(true);
        configuration.setCookieStorage(storage);
        return configuration;
    }

    @Before
    public void setupDispatcher() {
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath();
                String cookieHeader = request.getHeader("Cookie");
                if (path != null && path.startsWith("/login?user=")) {
                    String user = path.substring("/login?user=".length());
                    return new MockResponse()
                            .setResponseCode(200)
                            .addHeader("Set-Cookie", "SID=sid-" + user + "; Path=/")
                            .setBody("logged-in:" + user);
                }
                if ("/whoami".equals(path)) {
                    return new MockResponse()
                            .setResponseCode(200)
                            .setBody(cookieHeader == null ? "" : cookieHeader);
                }
                if ("/redirect-start".equals(path)) {
                    return new MockResponse()
                            .setResponseCode(302)
                            .addHeader("Location", "/redirect-target")
                            .addHeader("Set-Cookie", "HOP=jump; Path=/");
                }
                if ("/redirect-target".equals(path)) {
                    return new MockResponse()
                            .setResponseCode(200)
                            .setBody(cookieHeader == null ? "" : cookieHeader);
                }
                if ("/auth-error".equals(path)) {
                    return new MockResponse()
                            .setResponseCode(401)
                            .addHeader("Set-Cookie", "ERR_TOK=expired; Path=/")
                            .setBody("unauthorized");
                }
                return new MockResponse().setResponseCode(404);
            }
        });
    }

    @Test
    public void testLegacySingleArgStorageAndStrictPreserved() {
        final AtomicBoolean clearCalled = new AtomicBoolean(false);
        final ForestCookies holder = new ForestCookies();
        ForestCookieStorage legacy = new ForestCookieStorage() {
            @Override
            public ForestCookies load(ForestURL url) {
                ForestCookies c = new ForestCookies().strict(false);
                c.addAllCookies(holder.allCookies());
                return c;
            }

            @Override
            public void save(ForestCookies cookies) {
                holder.addAllCookies(cookies.allCookies());
            }

            @Override
            public void clear() {
                clearCalled.set(true);
            }
        };

        // 即使尚未存有任何 Cookie，旧 implementation 设置的 strict(false) 也必须跨新 3 参默认方法保留
        ForestCookies emptyTarget = new ForestCookies();
        legacy.load(null, ForestURL.create("http://127.0.0.1/whoami"), emptyTarget);
        assertThat(emptyTarget.strict()).isFalse();

        // request == null 时 save 也不 NPE
        legacy.save(null, new ForestCookies(Collections.singletonList(new ForestCookie("A", "1"))));
        assertThat(holder.size()).isEqualTo(1);
        legacy.clear();
        assertThat(clearCalled.get()).isTrue();
    }

    @Test
    public void testLegacyTwoArgStoragePreservesStrictFalseEvenWhenEmpty() {
        ForestCookieStorage legacyTwoArg = new ForestCookieStorage() {
            @Override
            public void load(ForestURL url, ForestCookies cookies) {
                cookies.strict(false);
                cookies.addCookie(new ForestCookie("LEGACY2", "ok"));
            }

            @Override
            public ForestCookies load(ForestURL url) {
                throw new AssertionError("不应跳过已覆写的 load(ForestURL, ForestCookies)");
            }

            @Override
            public void save(ForestCookies cookies) {
            }

            @Override
            public void clear() {
            }
        };

        ForestCookies out = new ForestCookies();
        legacyTwoArg.load(null, ForestURL.create("http://127.0.0.1/whoami"), out);
        assertThat(out.strict()).isFalse();
        assertThat(out.allCookies()).extracting(ForestCookie::getName).containsExactly("LEGACY2");

        // 集合为空时也须保留 strict(false)
        ForestCookieStorage emptyStrictTwoArg = new ForestCookieStorage() {
            @Override
            public void load(ForestURL url, ForestCookies cookies) {
                cookies.strict(false);
            }

            @Override
            public ForestCookies load(ForestURL url) {
                return new ForestCookies();
            }

            @Override
            public void save(ForestCookies cookies) {
            }

            @Override
            public void clear() {
            }
        };
        ForestCookies emptyOut = new ForestCookies();
        emptyStrictTwoArg.load(null, ForestURL.create("http://127.0.0.1/whoami"), emptyOut);
        assertThat(emptyOut.strict()).isFalse();
        assertThat(emptyOut.size()).isZero();
    }

    @Test
    public void testProxyAndSubInterfaceDefaultDelegation() {
        // JDK 动态代理实现 ForestCookieStorage，委派旧 2 参实现不发生默认方法反射误判
        ForestCookieStorage target = new ForestCookieStorage() {
            @Override
            public void load(ForestURL url, ForestCookies cookies) {
                cookies.addCookie(new ForestCookie("PROXY_OLD2", "v1"));
            }

            @Override
            public ForestCookies load(ForestURL url) {
                return new ForestCookies();
            }

            @Override
            public void save(ForestCookies cookies) {
            }

            @Override
            public void clear() {
            }
        };
        ForestCookieStorage proxy = (ForestCookieStorage) Proxy.newProxyInstance(
                ForestCookieStorage.class.getClassLoader(),
                new Class<?>[]{ForestCookieStorage.class},
                (p, method, args) -> method.invoke(target, args)
        );
        ForestConfiguration cfg = ForestConfiguration.createConfiguration();
        ForestRequest<?> req = cfg.get("http://127.0.0.1/test");
        ForestCookies loaded = new ForestCookies();
        proxy.load(req, req.url(), loaded);
        assertThat(loaded.allCookies()).extracting(ForestCookie::getName).containsExactly("PROXY_OLD2");

        // 子接口重声明 load(ForestRequest, ForestURL) 默认方法，同样通过 3 参入口命中
        SubCookieStorageInterface sub = new SubCookieStorageInterface() {
            @Override
            public ForestCookies load(ForestURL url) {
                return new ForestCookies();
            }

            @Override
            public void save(ForestCookies cookies) {
            }

            @Override
            public void clear() {
            }
        };
        req.addAttachment("tenant", "sub-t1");
        ForestCookies subOut = new ForestCookies();
        sub.load(req, req.url(), subOut);
        assertThat(subOut.allCookies()).extracting(ForestCookie::getValue).containsExactly("sub-t1");
    }

    @Test
    public void testRequestScopedMultiTenantIsolationSyncAsyncRedirectAndError() throws Exception {
        // 刻意仅覆写 2 参 load(ForestRequest, ForestURL) 与 save(ForestRequest, ForestCookies)，未覆写 3 参方法
        final Map<String, ForestCookies> tenantStore = new ConcurrentHashMap<>();
        final AtomicInteger saveOnErrorCount = new AtomicInteger(0);
        ForestCookieStorage tenantStorage = new ForestCookieStorage() {
            @Override
            public ForestCookies load(ForestRequest request, ForestURL url) {
                String tenant = request != null ? (String) request.getAttachment("tenant") : null;
                ForestCookies result = new ForestCookies();
                if (tenant != null && tenantStore.containsKey(tenant)) {
                    for (ForestCookie c : tenantStore.get(tenant)) {
                        if (c.matchURL(url)) {
                            result.addCookie(c);
                        }
                    }
                }
                return result;
            }

            @Override
            public ForestCookies load(ForestURL url) {
                return new ForestCookies();
            }

            @Override
            public void save(ForestRequest request, ForestCookies cookies) {
                String tenant = request != null ? (String) request.getAttachment("tenant") : "default";
                if (cookies != null && cookies.size() > 0) {
                    if (cookies.allCookies().stream().anyMatch(c -> "ERR_TOK".equals(c.getName()))) {
                        saveOnErrorCount.incrementAndGet();
                    }
                    tenantStore.computeIfAbsent(tenant, k -> new ForestCookies())
                            .addAllCookies(cookies.allCookies());
                }
            }

            @Override
            public void save(ForestCookies cookies) {
                throw new AssertionError("传入 ForestRequest 时不应退回无 request 的 save(ForestCookies)");
            }

            @Override
            public void clear() {
                tenantStore.clear();
            }
        };

        ForestConfiguration cfg = newConfig(tenantStorage);
        int port = server.getPort();
        String baseUrl = "http://127.0.0.1:" + port;

        // 1. 同域名同步登录两个租户 Alice / Bob
        cfg.get(baseUrl + "/login?user=alice").addAttachment("tenant", "tenant-alice").execute(ForestResponse.class);
        cfg.get(baseUrl + "/login?user=bob").addAttachment("tenant", "tenant-bob").execute(ForestResponse.class);

        // 2. 异步跨线程并发校验（完全依赖 ForestRequest attachment，无 ThreadLocal）
        CompletableFuture<String> aliceFut = cfg.get(baseUrl + "/whoami")
                .async()
                .addAttachment("tenant", "tenant-alice")
                .execute(new TypeReference<CompletableFuture<String>>() {});
        CompletableFuture<String> bobFut = cfg.get(baseUrl + "/whoami")
                .async()
                .addAttachment("tenant", "tenant-bob")
                .execute(new TypeReference<CompletableFuture<String>>() {});

        assertThat(aliceFut.get()).contains("SID=sid-alice").doesNotContain("sid-bob");
        assertThat(bobFut.get()).contains("SID=sid-bob").doesNotContain("sid-alice");

        // 3. 302 自动重定向链保存 Set-Cookie 并携带 attachment 透传下一跳
        ForestResponse<?> redirectResp = cfg.get(baseUrl + "/redirect-start")
                .setAutoRedirection(true)
                .addAttachment("tenant", "tenant-alice")
                .execute(ForestResponse.class);
        assertThat(redirectResp.getContent()).contains("SID=sid-alice").contains("HOP=jump");
        assertThat(tenantStore.get("tenant-bob").allCookies())
                .extracting(ForestCookie::getName)
                .doesNotContain("HOP");

        // 4. 4xx 错误响应下的 Set-Cookie 经过 MethodLifeCycleHandler.handleError -> handleSaveCookie 透传 ForestRequest
        ForestResponse<?> errResp = cfg.get(baseUrl + "/auth-error")
                .addAttachment("tenant", "tenant-bob")
                .onError((ex, req, res) -> {})
                .execute(ForestResponse.class);
        assertThat(errResp.getStatusCode()).isEqualTo(401);
        assertThat(saveOnErrorCount.get()).isGreaterThanOrEqualTo(1);
        assertThat(tenantStore.get("tenant-bob").allCookies())
                .extracting(ForestCookie::getName)
                .contains("ERR_TOK");
        assertThat(tenantStore.get("tenant-alice").allCookies())
                .extracting(ForestCookie::getName)
                .doesNotContain("ERR_TOK");
    }
}
