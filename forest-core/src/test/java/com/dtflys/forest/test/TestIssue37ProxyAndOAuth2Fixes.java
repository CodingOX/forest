package com.dtflys.forest.test;

import com.dtflys.forest.annotation.Get;
import com.dtflys.forest.annotation.HTTPProxy;
import com.dtflys.forest.annotation.Var;
import com.dtflys.forest.callback.HTTPProxySource;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.config.ForestProperties;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.extensions.OAuth2;
import com.dtflys.forest.handler.OAuth2DefinitionHandler;
import com.dtflys.forest.http.ForestProxy;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.interceptor.ForestInterceptor;
import com.dtflys.forest.lifecycles.authorization.OAuth2Token;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.Rule;
import org.junit.Test;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #37 离线回归测试（覆盖 OkHttp3 与 HttpClient 双后端）：
 * 1. @HTTPProxy(enabled=...) 支持字面量/${...}/#{...} 动态开关，禁用时不校验 host、不调用 HTTPProxySource；
 * 2. 非法 enabled 值抛 ForestRuntimeException 快速失败；
 * 3. 类级 + 方法级 @HTTPProxy 叠加继承与显式覆盖，同一客户端同一方法连续 true -> false -> true 动态切换双后端路由；
 * 4. @OAuth2 复用业务 ForestConfiguration、@HTTPProxy 代理联动（inheritProxy=true/false）、带端口 baseAddress 不污染完整 tokenUri、相对路径补齐、DI Handler 与全局拦截器重入防护。
 */
public class TestIssue37ProxyAndOAuth2Fixes extends ForestClientTest {

    @Rule
    public MockWebServer directServer = new MockWebServer();

    @Rule
    public MockWebServer proxyServer = new MockWebServer();

    @Rule
    public MockWebServer authServer = new MockWebServer();

    private static ForestConfiguration configuration;

    public TestIssue37ProxyAndOAuth2Fixes(String backend, String jsonConverter) {
        super(backend, jsonConverter, configuration = ForestConfiguration.createConfiguration());
    }

    public static class TrackingProxySource implements HTTPProxySource {
        static final AtomicInteger CALLS = new AtomicInteger(0);

        @Override
        public ForestProxy getProxy(ForestRequest request) {
            CALLS.incrementAndGet();
            final Object port = request.getVariableValue("proxyPort");
            return new ForestProxy("127.0.0.1", Integer.parseInt(String.valueOf(port)));
        }
    }

    public static class DiTokenHandler implements OAuth2DefinitionHandler {
        private final String customToken;

        public DiTokenHandler(String customToken) {
            this.customToken = customToken;
        }

        @Override
        public OAuth2Token getOAuth2Token(ForestResponse response, Map map) {
            final OAuth2Token token = new OAuth2Token();
            token.setAccess_token(customToken);
            token.setExpires_in(3600L);
            return token;
        }
    }

    public interface ProxySwitchClient {
        @Get("http://127.0.0.1:${directPort}/ping")
        @HTTPProxy(host = "127.0.0.1", port = "${proxyPort}", enabled = "${useProxy}")
        String callWithDynamicFlag(@Var("directPort") int directPort,
                                   @Var("proxyPort") int proxyPort,
                                   @Var("useProxy") String useProxy);

        @Get("http://127.0.0.1:${directPort}/disabled-missing-host")
        @HTTPProxy(host = "${missing.host}", port = "8888", enabled = " FALSE ")
        String callDisabledWithMissingHostVar(@Var("directPort") int directPort);

        @Get("http://127.0.0.1:${directPort}/disabled-source")
        @HTTPProxy(source = TrackingProxySource.class, enabled = "#{proxy.disabled.flag}")
        String callDisabledWithSource(@Var("directPort") int directPort, @Var("proxyPort") int proxyPort);

        @Get("http://127.0.0.1:${directPort}/invalid")
        @HTTPProxy(host = "127.0.0.1", port = "8888", enabled = "${badFlag}")
        ForestRequest<String> callInvalidEnabled(@Var("directPort") int directPort, @Var("badFlag") String badFlag);
    }

    @HTTPProxy(host = "127.0.0.1", port = "${proxyPort}")
    public interface ClassLayeredProxyClient {
        @Get("http://127.0.0.1:${directPort}/layered")
        @HTTPProxy(enabled = "${useProxy}")
        String callInheritedProxy(@Var("directPort") int directPort,
                                  @Var("proxyPort") int proxyPort,
                                  @Var("useProxy") String useProxy);

        @Get("http://127.0.0.1:${directPort}/override")
        @HTTPProxy(host = "127.0.0.1", port = "${overridePort}", enabled = "true")
        ForestRequest<String> callOverriddenProxy(@Var("directPort") int directPort,
                                                  @Var("proxyPort") int proxyPort,
                                                  @Var("overridePort") int overridePort);
    }

    public interface OAuth2ProxyClient {
        @OAuth2(
                tokenUri = "http://127.0.0.1:${authPort}/oauth/token",
                clientId = "c1",
                clientSecret = "s1",
                cacheId = "${cacheKey}",
                OAuth2TokenHandler = DiTokenHandler.class
        )
        @HTTPProxy(host = "127.0.0.1", port = "${proxyPort}", enabled = "${useProxy}")
        @Get("http://127.0.0.1:${directPort}/biz")
        String callWithInheritedProxy(@Var("authPort") int authPort,
                                       @Var("directPort") int directPort,
                                       @Var("proxyPort") int proxyPort,
                                       @Var("useProxy") String useProxy,
                                       @Var("cacheKey") String cacheKey);

        @OAuth2(
                tokenUri = "http://127.0.0.1:${authPort}/oauth/token-direct",
                clientId = "c2",
                clientSecret = "s2",
                cacheId = "${cacheKey}",
                inheritProxy = false
        )
        @HTTPProxy(host = "127.0.0.1", port = "${proxyPort}")
        @Get("http://127.0.0.1:${directPort}/biz-direct-auth")
        String callWithNonInheritedProxy(@Var("authPort") int authPort,
                                          @Var("directPort") int directPort,
                                          @Var("proxyPort") int proxyPort,
                                          @Var("cacheKey") String cacheKey);

        @OAuth2(
                tokenUri = "/oauth/relative-token",
                clientId = "c-rel",
                clientSecret = "s-rel"
        )
        @Get("http://127.0.0.1:${directPort}/biz-rel")
        String callRelativeTokenUri(@Var("directPort") int directPort);

        @OAuth2(
                tokenUri = "http://127.0.0.1/oauth/no-port-url",
                clientId = "c-noport",
                clientSecret = "s-noport"
        )
        @Get("http://127.0.0.1:${directPort}/biz-noport")
        ForestRequest<String> inspectFullUrlWithoutPort(@Var("directPort") int directPort);
    }

    @Test
    public void testDynamicProxySwitchTrueFalseTrueAcrossBothBackends() throws Exception {
        final ProxySwitchClient switchClient = configuration.createInstance(ProxySwitchClient.class);
        final ClassLayeredProxyClient layeredClient = configuration.createInstance(ClassLayeredProxyClient.class);

        // 同一客户端同一方法连续 true -> false -> true，验证双后端均实时切换路由（不被连接池缓存误复用）
        proxyServer.enqueue(new MockResponse().setBody("via-proxy-1"));
        directServer.enqueue(new MockResponse().setBody("via-direct-2"));
        proxyServer.enqueue(new MockResponse().setBody("via-proxy-3"));

        assertThat(switchClient.callWithDynamicFlag(directServer.getPort(), proxyServer.getPort(), "true"))
                .isEqualTo("via-proxy-1");
        assertThat(switchClient.callWithDynamicFlag(directServer.getPort(), proxyServer.getPort(), "false"))
                .isEqualTo("via-direct-2");
        assertThat(switchClient.callWithDynamicFlag(directServer.getPort(), proxyServer.getPort(), "TRUE"))
                .isEqualTo("via-proxy-3");

        assertThat(proxyServer.takeRequest(2, TimeUnit.SECONDS)).isNotNull();
        assertThat(directServer.takeRequest(2, TimeUnit.SECONDS)).isNotNull();
        assertThat(proxyServer.takeRequest(2, TimeUnit.SECONDS)).isNotNull();

        // 类级 + 方法级叠加：true -> false -> true 动态切换
        proxyServer.enqueue(new MockResponse().setBody("layered-proxy-1"));
        directServer.enqueue(new MockResponse().setBody("layered-direct-2"));
        proxyServer.enqueue(new MockResponse().setBody("layered-proxy-3"));

        assertThat(layeredClient.callInheritedProxy(directServer.getPort(), proxyServer.getPort(), "true"))
                .isEqualTo("layered-proxy-1");
        assertThat(layeredClient.callInheritedProxy(directServer.getPort(), proxyServer.getPort(), "false"))
                .isEqualTo("layered-direct-2");
        assertThat(layeredClient.callInheritedProxy(directServer.getPort(), proxyServer.getPort(), "true"))
                .isEqualTo("layered-proxy-3");

        // 方法级显式声明 host 时整体替换类级端口
        final ForestRequest<String> overriddenReq = layeredClient.callOverriddenProxy(directServer.getPort(), 1111, 2222);
        assertThat(overriddenReq.getProxy()).isNotNull();
        assertThat(overriddenReq.getProxy().getPort()).isEqualTo(2222);
    }

    @Test
    public void testDisabledSkipsHostAndSourceAndInvalidThrowsFailFast() {
        TrackingProxySource.CALLS.set(0);
        final ForestProperties oldProps = configuration.getProperties();
        configuration.setProperties(new ForestProperties() {
            @Override
            public String getProperty(String name, String defaultValue) {
                if ("proxy.disabled.flag".equals(name)) {
                    return "false";
                }
                return super.getProperty(name, defaultValue);
            }
        });
        try {
            final ProxySwitchClient client = configuration.createInstance(ProxySwitchClient.class);

            // enabled=" FALSE " 时不会求值 ${missing.host}
            directServer.enqueue(new MockResponse().setBody("no-host-eval"));
            assertThat(client.callDisabledWithMissingHostVar(directServer.getPort())).isEqualTo("no-host-eval");

            // enabled="#{proxy.disabled.flag}" 为 false 时绝不调用 HTTPProxySource
            directServer.enqueue(new MockResponse().setBody("no-source-call"));
            assertThat(client.callDisabledWithSource(directServer.getPort(), proxyServer.getPort())).isEqualTo("no-source-call");
            assertThat(TrackingProxySource.CALLS.get()).isEqualTo(0);

            // 非法 enabled 值（空串 / "0" / 拼写错误）快速抛异常
            for (String bad : new String[]{"", "0", "flase", "yes"}) {
                assertThatThrownBy(() -> client.callInvalidEnabled(directServer.getPort(), bad))
                        .isInstanceOf(ForestRuntimeException.class)
                        .hasMessageContaining("enabled");
            }
        } finally {
            configuration.setProperties(oldProps);
        }
    }

    @Test
    public void testOAuth2UsesBusinessConfigProxyInheritAndRelativeUrl() throws Exception {
        final DiTokenHandler diHandler = new DiTokenHandler("di-oauth-token");
        configuration.getForestObjectFactory().registerObject(DiTokenHandler.class, diHandler);

        final AtomicInteger globalCalls = new AtomicInteger(0);
        final ForestConfiguration customCfg = ForestConfiguration.createConfiguration();
        customCfg.setBackendName(configuration.getBackendName());
        customCfg.getForestObjectFactory().registerObject(DiTokenHandler.class, diHandler);
        customCfg.setInterceptors(java.util.Collections.singletonList(GlobalCounterInterceptor.class));
        GlobalCounterInterceptor.COUNT.set(0);

        final OAuth2ProxyClient client = customCfg.createInstance(OAuth2ProxyClient.class);

        // 1. inheritProxy=true 且开启代理：Token 请求与业务请求均经由 proxyServer
        proxyServer.enqueue(new MockResponse().setBody("{\"access_token\":\"ignored\",\"expires_in\":3600}"));
        proxyServer.enqueue(new MockResponse().setBody("biz-ok-1"));

        final String r1 = client.callWithInheritedProxy(
                authServer.getPort(), directServer.getPort(), proxyServer.getPort(), "true", "k1-" + customCfg.getBackendName());
        assertThat(r1).isEqualTo("biz-ok-1");
        final RecordedRequest proxiedTokenReq = proxyServer.takeRequest(2, TimeUnit.SECONDS);
        final RecordedRequest proxiedBizReq = proxyServer.takeRequest(2, TimeUnit.SECONDS);
        assertThat(proxiedTokenReq.getRequestLine()).contains("/oauth/token");
        assertThat(proxiedBizReq.getHeader("Authorization")).isEqualTo("Bearer di-oauth-token");
        // Token 请求和业务请求均通过业务 ForestConfiguration 触发了全局拦截器
        assertThat(GlobalCounterInterceptor.COUNT.get()).isEqualTo(2);

        // 2. inheritProxy=false：Token 请求直连 authServer，业务请求仍走 proxyServer
        authServer.enqueue(new MockResponse().setBody("{\"access_token\":\"direct-tok\",\"expires_in\":3600}"));
        proxyServer.enqueue(new MockResponse().setBody("biz-ok-2"));

        final String r2 = client.callWithNonInheritedProxy(
                authServer.getPort(), directServer.getPort(), proxyServer.getPort(), "k2-" + customCfg.getBackendName());
        assertThat(r2).isEqualTo("biz-ok-2");
        final RecordedRequest directTokenReq = authServer.takeRequest(2, TimeUnit.SECONDS);
        final RecordedRequest proxiedBizReq2 = proxyServer.takeRequest(2, TimeUnit.SECONDS);
        assertThat(directTokenReq.getPath()).contains("/oauth/token-direct");
        assertThat(proxiedBizReq2.getHeader("Authorization")).isEqualTo("Bearer direct-tok");

        // 3. 相对路径 tokenUri（无全局 baseAddress）从业务请求补齐 host/port
        directServer.enqueue(new MockResponse().setBody("{\"access_token\":\"rel-tok\",\"expires_in\":3600}"));
        directServer.enqueue(new MockResponse().setBody("biz-rel-ok"));
        assertThat(client.callRelativeTokenUri(directServer.getPort())).isEqualTo("biz-rel-ok");
        final RecordedRequest relTokenReq = directServer.takeRequest(2, TimeUnit.SECONDS);
        final RecordedRequest relBizReq = directServer.takeRequest(2, TimeUnit.SECONDS);
        assertThat(relTokenReq.getPath()).isEqualTo("/oauth/relative-token");
        assertThat(relBizReq.getHeader("Authorization")).isEqualTo("Bearer rel-tok");
    }

    @Test
    public void testOAuth2FullUrlWithoutPortNotPollutedByBaseAddressAndReentrantGuard() throws Exception {
        final ForestConfiguration baseCfg = ForestConfiguration.createConfiguration();
        baseCfg.setBackendName(configuration.getBackendName());
        baseCfg.setBaseAddressHost("base.example.invalid");
        baseCfg.setBaseAddressPort(9999);

        final AtomicBoolean reentrantTriggered = new AtomicBoolean(false);
        final OAuth2ProxyClient[] holder = new OAuth2ProxyClient[1];
        ReentrantTestInterceptor.ON_BEFORE = req -> {
            if (!reentrantTriggered.get() && req.url().getPath().contains("/oauth/token")) {
                reentrantTriggered.set(true);
                holder[0].callWithNonInheritedProxy(authServer.getPort(), directServer.getPort(), proxyServer.getPort(), "reentrant-key");
            }
        };
        try {
            // 验证全局 baseAddressPort=9999 不污染无端口的完整 tokenUri
            final ForestConfiguration captureCfg = ForestConfiguration.createConfiguration();
            captureCfg.setBackendName(configuration.getBackendName());
            captureCfg.setBaseAddressHost("base.example.invalid");
            captureCfg.setBaseAddressPort(9999);
            captureCfg.setInterceptors(java.util.Collections.singletonList(CaptureTokenRequestUrlInterceptor.class));
            CaptureTokenRequestUrlInterceptor.CAPTURED_URL = null;

            final OAuth2ProxyClient urlClient = captureCfg.createInstance(OAuth2ProxyClient.class);
            assertThatThrownBy(() -> urlClient.inspectFullUrlWithoutPort(directServer.getPort()).execute())
                    .isInstanceOf(ForestRuntimeException.class);
            assertThat(CaptureTokenRequestUrlInterceptor.CAPTURED_URL).isEqualTo("http://127.0.0.1/oauth/no-port-url");

            // 验证全局拦截器重入同一 cacheId 快速失败且 finally 清理后后续同线程请求可恢复
            final ForestConfiguration reentrantCfg = ForestConfiguration.createConfiguration();
            reentrantCfg.setBackendName(configuration.getBackendName());
            reentrantCfg.setInterceptors(java.util.Collections.singletonList(ReentrantTestInterceptor.class));
            holder[0] = reentrantCfg.createInstance(OAuth2ProxyClient.class);

            assertThatThrownBy(() -> holder[0].callWithNonInheritedProxy(
                    authServer.getPort(), directServer.getPort(), proxyServer.getPort(), "reentrant-key"))
                    .isInstanceOf(ForestRuntimeException.class)
                    .hasMessageContaining("Reentrant OAuth2 token request");

            // 重入失败清理 ThreadLocal 后，禁用重入钩子，同线程再次调用同一 cacheKey 应可成功
            ReentrantTestInterceptor.ON_BEFORE = null;
            authServer.enqueue(new MockResponse().setBody("{\"access_token\":\"recovered\",\"expires_in\":3600}"));
            proxyServer.enqueue(new MockResponse().setBody("recovered-ok"));
            assertThat(holder[0].callWithNonInheritedProxy(
                    authServer.getPort(), directServer.getPort(), proxyServer.getPort(), "reentrant-key"))
                    .isEqualTo("recovered-ok");
        } finally {
            ReentrantTestInterceptor.ON_BEFORE = null;
            CaptureTokenRequestUrlInterceptor.CAPTURED_URL = null;
        }
    }

    public static class GlobalCounterInterceptor implements ForestInterceptor {
        static final AtomicInteger COUNT = new AtomicInteger(0);

        @Override
        public boolean beforeExecute(ForestRequest request) {
            COUNT.incrementAndGet();
            return true;
        }
    }

    public static class CaptureTokenRequestUrlInterceptor implements ForestInterceptor {
        static String CAPTURED_URL;

        @Override
        public boolean beforeExecute(ForestRequest request) {
            if (request.url().getPath().contains("/oauth/no-port-url")) {
                CAPTURED_URL = request.url().toURLString();
                throw new ForestRuntimeException("abort-after-capture");
            }
            return true;
        }
    }

    public static class ReentrantTestInterceptor implements ForestInterceptor {
        static java.util.function.Consumer<ForestRequest> ON_BEFORE;

        @Override
        public boolean beforeExecute(ForestRequest request) {
            if (ON_BEFORE != null) {
                ON_BEFORE.accept(request);
            }
            return true;
        }
    }
}
