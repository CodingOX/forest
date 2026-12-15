package com.dtflys.forest.backend.okhttp3.conn;

import com.dtflys.forest.backend.ForestConnectionManager;
import com.dtflys.forest.backend.HttpBackend;
import com.dtflys.forest.backend.SocksAuthenticator;
import com.dtflys.forest.backend.okhttp3.OkHttp3Backend;
import com.dtflys.forest.backend.okhttp3.OkHttpClientProvider;
import com.dtflys.forest.backend.okhttp3.response.OkHttpResponseBody;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.handler.LifeCycleHandler;
import com.dtflys.forest.http.ForestHeaderMap;
import com.dtflys.forest.http.ForestProtocol;
import com.dtflys.forest.http.ForestProxy;
import com.dtflys.forest.http.ForestProxyType;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.ssl.ForestX509TrustManager;
import com.dtflys.forest.ssl.SSLKeyStore;
import com.dtflys.forest.ssl.TrustAllManager;
import com.dtflys.forest.utils.StringUtils;
import com.dtflys.forest.utils.TimeUtils;
import okhttp3.Authenticator;
import okhttp3.ConnectionPool;
import okhttp3.Credentials;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;

import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.X509TrustManager;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.nio.charset.Charset;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * @author gongjun[jun.gong@thebeastshop.com]
 * @since 2018-02-27 17:10
 */
public class OkHttp3ConnectionManager implements ForestConnectionManager {

    /**
     * connection pool
     */
    private volatile ConnectionPool pool;

    private volatile DefaultOkHttpClientProvider defaultOkHttpClientProvider;

    private volatile boolean inited = false;

    /**
     * 协议版本: http 1.0
     */
    private final static List<Protocol> HTTP_1_0 = Arrays.asList(Protocol.HTTP_1_0, Protocol.HTTP_1_1);

    /**
     * 协议版本: http 1.1
     */
    private final static List<Protocol> HTTP_1_1 = Arrays.asList(Protocol.HTTP_1_1);

    /**
     * 协议版本: http 2
     */
    private final static List<Protocol> HTTP_2 = Arrays.asList(Protocol.HTTP_2, Protocol.HTTP_1_1);

    /**
     * 协议版本映射表
     */
    private final static Map<ForestProtocol, List<Protocol>> PROTOCOL_VERSION_MAP = new HashMap<>();

    /**
     * 默认信任管理
     */
    private final static TrustAllManager DEFAULT_TRUST_MANAGER = new TrustAllManager();


    static {
        PROTOCOL_VERSION_MAP.put(ForestProtocol.HTTP_1_0, HTTP_1_0);
        PROTOCOL_VERSION_MAP.put(ForestProtocol.HTTP_1_1, HTTP_1_1);
        PROTOCOL_VERSION_MAP.put(ForestProtocol.HTTP_2, HTTP_2);
    }


    public OkHttp3ConnectionManager() {
    }

    public X509TrustManager getX509TrustManager(ForestRequest request) {
        try {
            final SSLKeyStore sslKeyStore = request.getKeyStore();
            if (sslKeyStore == null ||
                    sslKeyStore.getTrustStore() == null ||
                    sslKeyStore.getInputStream() == null) {
                return DEFAULT_TRUST_MANAGER;
            }
            return new ForestX509TrustManager(request.getKeyStore());
        } catch (Exception e) {
            throw new ForestRuntimeException(e);
        }
    }


    private List<Protocol> getProtocols(ForestRequest request) {
        final ForestProtocol protocol = Optional.ofNullable(request.getProtocol())
                .orElse(ForestProtocol.HTTP_1_0);
        return PROTOCOL_VERSION_MAP.get(protocol);
    }

    public static class DefaultOkHttpClientProvider implements OkHttpClientProvider {

        private OkHttp3ConnectionManager connectionManager;

        @Override
        public OkHttpClient getClient(ForestRequest request, LifeCycleHandler lifeCycleHandler) {
            if (connectionManager == null) {
                synchronized (this) {
                    if (connectionManager == null) {
                        final ForestConfiguration configuration = request.getConfiguration();
                        connectionManager = (OkHttp3ConnectionManager) configuration
                                .getBackendSelector()
                                .select(OkHttp3Backend.NAME, configuration)
                                .getConnectionManager();
                        if (!connectionManager.isInitialized()) {
                            connectionManager.init(configuration);
                        }
                    }
                }
            }
            final int connectTimeout = request.resolveConnectTimeout();
            final int readTimeout = request.resolveReadTimeout();
            final int writeTimeout = request.resolveWriteTimeout();

            final OkHttpClient.Builder builder = new OkHttpClient.Builder()
                    .connectionPool(connectionManager.pool)
                    .connectTimeout(connectTimeout, TimeUnit.MILLISECONDS)
                    .readTimeout(request.isSSE() ? Integer.MAX_VALUE : readTimeout, TimeUnit.MILLISECONDS)
                    .writeTimeout(writeTimeout, TimeUnit.MILLISECONDS)
                    .protocols(connectionManager.getProtocols(request))
                    .followRedirects(false)
                    .followSslRedirects(false);

            // set proxy
            final ForestProxy proxy = request.getProxy();
            if (proxy != null) {
                final String username = proxy.getUsername();
                final String password = proxy.getPassword();
                final Proxy.Type type = proxy.getType() == ForestProxyType.SOCKS ? Proxy.Type.SOCKS : Proxy.Type.HTTP;
                final Proxy okProxy = new Proxy(type, new InetSocketAddress(proxy.getHost(), proxy.getPort()));
                builder.proxy(okProxy);
                if (type == Proxy.Type.HTTP) {
                    if (StringUtils.isNotEmpty(username) || !proxy.getHeaders().isEmpty()) {
                        builder.proxyAuthenticator((route, response) -> {
                            final boolean preemptive = "Preemptive Authenticate".equals(response.message())
                                    && response.priorResponse() == null;
                            // 防止真实 407 场景下因代理持续拒签而陷入无限重试循环
                            if (!preemptive && response.priorResponse() != null && response.priorResponse().code() == 407) {
                                return null;
                            }
                            final Charset charset = StringUtils.isNotEmpty(proxy.getCharset()) ?
                                    Charset.forName(proxy.getCharset()) : null;

                            final Map<String, String> headersToApply = new LinkedHashMap<>();
                            final ForestHeaderMap proxyHeaders = proxy.getHeaders();
                            if (!proxyHeaders.isEmpty()) {
                                for (Map.Entry<String, String> entry : proxyHeaders.entrySet()) {
                                    if (entry.getKey() != null && entry.getValue() != null) {
                                        headersToApply.put(entry.getKey(), entry.getValue());
                                    }
                                }
                            }
                            // OkHttp 4 的 Credentials.basic 对 username/password 强制非空校验，需提前规避 null
                            if (!proxyHeaders.containsKey("Proxy-Authorization") && StringUtils.isNotEmpty(username)) {
                                final String safePassword = password != null ? password : "";
                                final String credential = charset != null
                                        ? Credentials.basic(username, safePassword, charset)
                                        : Credentials.basic(username, safePassword);
                                headersToApply.put("Proxy-Authorization", credential);
                            }
                            if (headersToApply.isEmpty()) {
                                return null;
                            }
                            if (!preemptive) {
                                // 若本次 407 对应请求已携带完全一致的全部代理头，继续重发无意义，直接终止循环
                                boolean allAlreadySent = true;
                                for (Map.Entry<String, String> entry : headersToApply.entrySet()) {
                                    if (!entry.getValue().equals(response.request().header(entry.getKey()))) {
                                        allAlreadySent = false;
                                        break;
                                    }
                                }
                                if (allAlreadySent) {
                                    return null;
                                }
                            }
                            final Request.Builder proxyBuilder = response.request().newBuilder();
                            for (Map.Entry<String, String> entry : headersToApply.entrySet()) {
                                // 使用幂等 header() 覆盖，避免重发叠加重复头；同时不再无条件删除 User-Agent / Proxy-Connection
                                proxyBuilder.header(entry.getKey(), entry.getValue());
                            }
                            return proxyBuilder.build();
                        });
                    }
                    if (!proxy.getHeaders().isEmpty()) {
                        // 对不返回 407 质询的普通 HTTP 代理直连请求预发送自定义代理头；HTTPS 隧道内源站请求（isHttps == true）绝不注入
                        builder.addNetworkInterceptor(chain -> {
                            final Request origReq = chain.request();
                            if (chain.connection() != null
                                    && chain.connection().route().proxy().type() == Proxy.Type.HTTP
                                    && !origReq.isHttps()) {
                                final Request.Builder reqBuilder = origReq.newBuilder();
                                for (Map.Entry<String, String> entry : proxy.getHeaders().entrySet()) {
                                    if (entry.getKey() != null && entry.getValue() != null) {
                                        reqBuilder.header(entry.getKey(), entry.getValue());
                                    }
                                }
                                return chain.proceed(reqBuilder.build());
                            }
                            return chain.proceed(origReq);
                        });
                    }
                } else if (type == Proxy.Type.SOCKS) {
                    builder.addInterceptor(chain -> {
                        boolean hasProxyAuthenticator = false;
                        if (StringUtils.isNotEmpty(username)) {
                            SocksAuthenticator.getInstance().setPasswordAuthenticator(username, password);
                            hasProxyAuthenticator = true;
                        }
                        try {
                            return chain.proceed(chain.request());
                        } finally {
                            if (hasProxyAuthenticator) {
                                SocksAuthenticator.getInstance().removePasswordAuthenticator();
                            }
                        }
                    });
                }

            }

            if (request.isSSL()) {
                final SSLSocketFactory sslSocketFactory = request.getSSLSocketFactory();
                builder
                        .sslSocketFactory(
                                sslSocketFactory,
                                connectionManager.getX509TrustManager(request))
                        .hostnameVerifier(request.hostnameVerifier());
            }

            // add default interceptor
            if (request.getOnProgress() != null) {
                builder.addNetworkInterceptor(chain -> {
                    final Response response = chain.proceed(chain.request());
                    return response.newBuilder()
                            .body(new OkHttpResponseBody(
                                    request,
                                    response.body(),
                                    lifeCycleHandler))
                            .build();
                });
            }
            final OkHttpClient newClient = builder.build();
            return newClient;

        }
    }




    public OkHttpClient getClient(ForestRequest request, LifeCycleHandler lifeCycleHandler) {
        final ForestConfiguration configuration = request.getConfiguration();
        final String key = "ok;" + request.clientKey();
        // 携带 onProgress 回调时会注册捕获当前 request/lifeCycleHandler 的网络拦截器，不可复用到客户端缓存
        final boolean canCacheClient = request.cacheBackendClient() && !request.isDownloadFile() && request.getOnProgress() == null;
        if (canCacheClient) {
            final OkHttpClient cachedClient = configuration.getBackendClient(key);
            if (cachedClient != null) {
                return cachedClient;
            }
        }

        OkHttpClientProvider provider = defaultOkHttpClientProvider;
        Object client = request.getBackendClient();
        if (client != null) {
            if (client instanceof OkHttpClient) {
                return (OkHttpClient) client;
            }
            if (client instanceof OkHttpClientProvider) {
                provider = (OkHttpClientProvider) client;
            } else {
                throw new ForestRuntimeException("[Forest] Backend '" +
                        request.getBackend().getName() +
                        "' does not support client of type '" +
                        client.getClass().getName() + "'");
            }
        }
        final OkHttpClient newClient = provider.getClient(request, lifeCycleHandler);
        if (canCacheClient) {
            configuration.putBackendClientToCache(key, newClient);
        }
        return newClient;
    }

    @Override
    public boolean isInitialized() {
        return inited;
    }

    @Override
    public synchronized void init(ForestConfiguration configuration) {
        if (!inited) {
            pool = new ConnectionPool();
            defaultOkHttpClientProvider = new DefaultOkHttpClientProvider();
            inited = true;
        }
    }

    /**
     * 获取OkHttp连接池对象
     *
     * @return {@link ConnectionPool}实例
     */
    public ConnectionPool getOkHttpPool() {
        return pool;
    }

}
