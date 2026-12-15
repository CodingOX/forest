package com.dtflys.forest.backend.httpclient.conn;

import com.dtflys.forest.backend.ForestConnectionManager;
import com.dtflys.forest.backend.HttpConnectionConstants;
import com.dtflys.forest.backend.httpclient.HttpClientProvider;
import com.dtflys.forest.backend.httpclient.HttpclientBackend;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.handler.LifeCycleHandler;
import com.dtflys.forest.http.ForestHeaderMap;
import com.dtflys.forest.http.ForestProxy;
import com.dtflys.forest.http.ForestProxyType;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.utils.StringUtils;
import com.dtflys.forest.utils.TimeUtils;
import org.apache.http.HttpClientConnection;
import org.apache.http.HttpException;
import org.apache.http.HttpHost;
import org.apache.http.HttpRequest;
import org.apache.http.HttpResponse;
import org.apache.http.auth.AuthScope;
import org.apache.http.auth.UsernamePasswordCredentials;
import org.apache.http.client.CredentialsProvider;
import org.apache.http.client.HttpClient;
import org.apache.http.client.config.CookieSpecs;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.protocol.HttpClientContext;
import org.apache.http.config.ConnectionConfig;
import org.apache.http.config.Registry;
import org.apache.http.config.RegistryBuilder;
import org.apache.http.config.SocketConfig;
import org.apache.http.conn.routing.RouteInfo;
import org.apache.http.conn.socket.ConnectionSocketFactory;
import org.apache.http.impl.client.BasicCredentialsProvider;
import org.apache.http.impl.client.HttpClientBuilder;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.impl.conn.PoolingHttpClientConnectionManager;
import org.apache.http.protocol.HttpContext;
import org.apache.http.protocol.HttpRequestExecutor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * @author gongjun[jun.gong@thebeastshop.com]
 * @since 2017-04-20 17:23
 */
public class HttpclientConnectionManager implements ForestConnectionManager {
    private DefaultHttpClientProvider defaultHttpClientProvider;
    private PoolingHttpClientConnectionManager tsConnectionManager;

    private boolean inited = false;

    public HttpclientConnectionManager() {
    }

    @Override
    public boolean isInitialized() {
        return inited;
    }

    @Override
    public synchronized void init(ForestConfiguration configuration) {
        if (!inited) {
            try {
                Integer maxConnections = configuration.getMaxConnections() != null ?
                        configuration.getMaxConnections() : HttpConnectionConstants.DEFAULT_MAX_TOTAL_CONNECTIONS;
                Registry<ConnectionSocketFactory> socketFactoryRegistry =
                        RegistryBuilder.<ConnectionSocketFactory>create()
                                .register("https", new ForestSSLConnectionFactory())
                                .register("http", new ForestConnectionFactory())
                                .build();
                ConnectionConfig connectionConfig = ConnectionConfig.custom()
                        .setBufferSize(1024)
                        .setCharset(StandardCharsets.UTF_8)
                        .build();
                tsConnectionManager = new PoolingHttpClientConnectionManager(socketFactoryRegistry);
                tsConnectionManager.setMaxTotal(maxConnections);
                tsConnectionManager.setDefaultMaxPerRoute(Integer.MAX_VALUE);
                tsConnectionManager.setValidateAfterInactivity(60);
                tsConnectionManager.setDefaultConnectionConfig(connectionConfig);
                // 为连接池配置默认 SocketConfig.soTimeout，避免未设置请求上下文时的底层 Socket 默认 0 无限挂起
                final int defaultSoTimeout = resolveDefaultPoolSoTimeout(configuration);
                tsConnectionManager.setDefaultSocketConfig(SocketConfig.custom()
                        .setSoTimeout(defaultSoTimeout)
                        .build());
                defaultHttpClientProvider = new DefaultHttpClientProvider();
                inited = true;
            } catch (Throwable th) {
                throw new ForestRuntimeException(th);
            }
        }
    }


    public static class DefaultHttpClientProvider implements HttpClientProvider {

        private HttpclientConnectionManager connectionManager;

        @Override
        public HttpClient getClient(ForestRequest request, LifeCycleHandler lifeCycleHandler) {
            if (connectionManager == null) {
                synchronized (this) {
                    if (connectionManager == null) {
                        ForestConfiguration configuration = request.getConfiguration();
                        connectionManager = (HttpclientConnectionManager) configuration
                                .getBackendSelector()
                                .select(HttpclientBackend.NAME, configuration)
                                .getConnectionManager();
                        if (!connectionManager.isInitialized()) {
                            connectionManager.init(configuration);
                        }
                    }
                }
            }
            final HttpClientBuilder builder = HttpClients.custom();
            builder.setConnectionManager(connectionManager.tsConnectionManager);
            builder.setConnectionManagerShared(true);

            final RequestConfig.Builder configBuilder = RequestConfig.custom();
            // 统一从原始配置解析有效超时（保证 >= 0：0 为显式无限，负值已回落默认值）
            final int connectTimeout = request.resolveConnectTimeout();
            final int readTimeout = request.resolveReadTimeout();
            // 设置请求连接超时时间
            configBuilder.setConnectTimeout(connectTimeout);
            // 设置请求数据传输超时时间（Apache MainClientExec 对 >= 0 均会覆盖复用连接的 soTimeout）
            configBuilder.setSocketTimeout(request.isSSE() ? Integer.MAX_VALUE : readTimeout);

            configBuilder.setConnectionRequestTimeout(connectTimeout);
            // 设置Cookie策略
            configBuilder.setCookieSpec(CookieSpecs.IGNORE_COOKIES);
            // 禁止自动重定向
            configBuilder.setRedirectsEnabled(false);

            final ForestProxy forestProxy = request.getProxy();
            if (forestProxy != null) {
                final String username = forestProxy.getUsername();
                final String password = forestProxy.getPassword();

                if (forestProxy.getType() == ForestProxyType.HTTP) {
                    final HttpHost proxy = new HttpHost(forestProxy.getHost(), forestProxy.getPort());
                    // 仅在 username 非空时构造 BasicCredentialsProvider，避免无用户名仅自定义代理头时抛 IllegalArgumentException
                    if (StringUtils.isNotEmpty(username)) {
                        final CredentialsProvider provider = new BasicCredentialsProvider();
                        provider.setCredentials(
                                new AuthScope(proxy),
                                new UsernamePasswordCredentials(
                                        username,
                                        password != null ? password : ""));
                        builder.setDefaultCredentialsProvider(provider);
                    }
                    // 通过自定义 HttpRequestExecutor 仅向 HTTPS CONNECT 隧道及非隧道 HTTP 代理请求注入代理头，杜绝向 HTTPS 源站泄漏
                    if (!forestProxy.getHeaders().isEmpty()) {
                        builder.setRequestExecutor(new ForestProxyHttpRequestExecutor(forestProxy));
                    }
                    configBuilder.setProxy(proxy);
                }
            }
            RequestConfig requestConfig = configBuilder.build();
            return builder
                    .setDefaultRequestConfig(requestConfig)
                    .disableContentCompression()
                    .build();
        }
    }

    private static int resolveDefaultPoolSoTimeout(final ForestConfiguration configuration) {
        if (configuration != null) {
            if (TimeUtils.isNotNone(configuration.getReadTimeout())) {
                return configuration.getReadTimeout();
            }
            if (TimeUtils.isNotNone(configuration.getTimeout())) {
                return configuration.getTimeout();
            }
        }
        return 3000;
    }

    /**
     * 专责 HTTP 代理自定义头注入的执行器：
     * <ul>
     *     <li>对 HTTPS 代理 {@code CONNECT} 请求（位于 Apache {@code MainClientExec} 清理旧 {@code Proxy-Authorization} 之后）幂等写入代理头；</li>
     *     <li>对普通 HTTP 代理直连请求（{@code route.getProxyHost() != null && !route.isTunnelled()}）幂等写入代理头；</li>
     *     <li>对已建立 TLS 隧道内发往目标源站的 HTTPS 请求绝不注入代理头，防止凭据泄漏。</li>
     * </ul>
     */
    private static class ForestProxyHttpRequestExecutor extends HttpRequestExecutor {
        private final ForestProxy forestProxy;

        private ForestProxyHttpRequestExecutor(ForestProxy forestProxy) {
            this.forestProxy = forestProxy;
        }

        @Override
        public HttpResponse execute(HttpRequest request, HttpClientConnection conn, HttpContext context)
                throws IOException, HttpException {
            if (shouldAttachProxyHeaders(request, context)) {
                final ForestHeaderMap proxyHeaders = forestProxy.getHeaders();
                if (proxyHeaders != null && !proxyHeaders.isEmpty()) {
                    for (Map.Entry<String, String> entry : proxyHeaders.entrySet()) {
                        if (entry.getKey() != null && entry.getValue() != null) {
                            request.setHeader(entry.getKey(), entry.getValue());
                        }
                    }
                }
            }
            return super.execute(request, conn, context);
        }

        private static boolean shouldAttachProxyHeaders(HttpRequest request, HttpContext context) {
            if (request == null) {
                return false;
            }
            if ("CONNECT".equalsIgnoreCase(request.getRequestLine().getMethod())) {
                return true;
            }
            if (context != null) {
                final RouteInfo route = HttpClientContext.adapt(context).getHttpRoute();
                return route != null && route.getProxyHost() != null && !route.isTunnelled();
            }
            return false;
        }
    }

    public HttpClient getHttpClient(final ForestRequest request, final LifeCycleHandler lifeCycleHandler) {
        final ForestConfiguration configuration = request.getConfiguration();
        final String key = "hc;" + request.clientKey();
        final boolean canCacheClient = request.cacheBackendClient();
        if (canCacheClient) {
            final HttpClient cachedClient = configuration.getBackendClient(key);
            if (cachedClient != null) {
                return cachedClient;
            }
        }

        HttpClientProvider provider = defaultHttpClientProvider;
        final Object client = request.getBackendClient();
        if (client != null) {
            if (client instanceof HttpClient) {
                return (HttpClient) client;
            }
            if (client instanceof HttpClientProvider) {
                provider = (HttpClientProvider) client;
            } else {
                throw new ForestRuntimeException("[Forest] Backend '" +
                        request.getBackend().getName() +
                        "' does not support client of type '" +
                        client.getClass().getName() + "'");
            }
        }
        final HttpClient httpClient = provider.getClient(request, lifeCycleHandler);
        if (canCacheClient) {
            configuration.putBackendClientToCache(key, httpClient);
        }
        return httpClient;
    }

    /**
     * 获取Httpclient连接池管理对象
     *
     * @return {@link PoolingHttpClientConnectionManager}实例
     */
    @Deprecated
    public static PoolingHttpClientConnectionManager getPoolingHttpClientConnectionManager() {
        return null;
    }

}
