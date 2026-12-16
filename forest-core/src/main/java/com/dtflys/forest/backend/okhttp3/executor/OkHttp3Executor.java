package com.dtflys.forest.backend.okhttp3.executor;

import com.dtflys.forest.backend.BodyBuilder;
import com.dtflys.forest.backend.HttpExecutor;
import com.dtflys.forest.backend.ResponseHandler;
import com.dtflys.forest.backend.okhttp3.body.OkHttp3BodyBuilder;
import com.dtflys.forest.backend.okhttp3.logging.OkHttp3LogBodyMessage;
import com.dtflys.forest.backend.url.QueryableURLBuilder;
import com.dtflys.forest.backend.url.URLBuilder;
import com.dtflys.forest.exceptions.ForestAbortException;
import com.dtflys.forest.exceptions.ForestRetryException;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestHeader;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestRequestType;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.http.ForestResponseFactory;
import com.dtflys.forest.lifecycles.file.DownloadLifeCycle;
import com.dtflys.forest.logging.LogBodyMessage;
import com.dtflys.forest.logging.LogConfiguration;
import com.dtflys.forest.logging.ForestLogHandler;
import com.dtflys.forest.logging.LogHeaderMessage;
import com.dtflys.forest.logging.RequestLogMessage;
import com.dtflys.forest.logging.RequestProxyLogMessage;
import com.dtflys.forest.logging.ResponseLogMessage;
import com.dtflys.forest.pool.FixedRequestPool;
import com.dtflys.forest.reflection.MethodLifeCycleHandler;
import com.dtflys.forest.utils.ForestCache;
import com.dtflys.forest.utils.ForestDataType;
import com.dtflys.forest.utils.GzipUtils;
import com.dtflys.forest.utils.ReflectUtils;
import com.dtflys.forest.utils.RequestNameValue;
import com.dtflys.forest.utils.StringUtils;
import com.dtflys.forest.backend.okhttp3.conn.OkHttp3ConnectionManager;
import com.dtflys.forest.backend.okhttp3.response.OkHttp3ForestResponseFactory;
import com.dtflys.forest.backend.okhttp3.response.OkHttp3ResponseFuture;
import com.dtflys.forest.backend.okhttp3.response.OkHttp3ResponseHandler;
import com.dtflys.forest.converter.json.ForestJsonConverter;
import com.dtflys.forest.exceptions.ForestNetworkException;
import com.dtflys.forest.handler.LifeCycleHandler;
import com.dtflys.forest.mapping.MappingTemplate;
import okhttp3.Call;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.SocketAddress;
import java.util.Date;
import java.util.List;


/**
 * @author gongjun[jun.gong@thebeastshop.com]
 * @since 2018-02-27 17:55
 */
public class OkHttp3Executor implements HttpExecutor {

    private static final BodyBuilder BODY_BUILDER = new OkHttp3BodyBuilder();

    private static final URLBuilder URL_BUILDER = new QueryableURLBuilder();

    private static final RequestBody EMPTY_REQUEST_BODY = RequestBody.create(new byte[0], null);

    private final static OkHttp3ForestResponseFactory responseFactory = new OkHttp3ForestResponseFactory();

    protected final ForestRequest request;

    private final OkHttp3ConnectionManager connectionManager;

    private final OkHttp3ResponseHandler okHttp3ResponseHandler;



    private Call call;

    protected RequestLogMessage buildRequestMessage(
            LogConfiguration logConfiguration, int retryCount, Request okRequest) {
        final RequestLogMessage message = new RequestLogMessage();
        final HttpUrl url = okRequest.url();
        final String scheme = url.scheme().toUpperCase();
        final String uri = url.toString();
        final String method = okRequest.method();
        message.setUri(uri);
        message.setType(method);
        message.setScheme(scheme);
        message.setRetryCount(retryCount);
        if (logConfiguration.isLogRequestHeaders()) {
            setLogHeaders(message, okRequest);
        }
        if (logConfiguration.isLogRequestBody()) {
            setLogBody(message, okRequest);
        }
        return message;
    }

    protected void setLogHeaders(RequestLogMessage message, Request okRequest) {
        final Headers headers = okRequest.headers();
        for (int i = 0; i < headers.size(); i++) {
            final String name = headers.name(i);
            final String value = headers.value(i);
            message.addHeader(new LogHeaderMessage(name, value));
        }
    }

    protected void setLogBody(RequestLogMessage message, Request okRequest) {
        final RequestBody requestBody = okRequest.body();
        final LogBodyMessage logBodyMessage = new OkHttp3LogBodyMessage(requestBody);
        message.setBody(logBodyMessage);
    }


    public void logRequest(int retryCount,  Request okRequest, OkHttpClient okHttpClient) {
        final LogConfiguration logConfiguration = request.getLogConfiguration();
        if (!logConfiguration.isLogEnabled() || !logConfiguration.isLogRequest()) {
            return;
        }
        final RequestLogMessage logMessage = buildRequestMessage(logConfiguration, retryCount, okRequest);
        logMessage.setRequest(request);
        logMessage.setRetryCount(retryCount);
        final Proxy proxy = okHttpClient.proxy();
        if (proxy != null) {
            final RequestProxyLogMessage proxyLogMessage = new RequestProxyLogMessage();
            final SocketAddress address = proxy.address();
            if (address instanceof InetSocketAddress) {
                final InetSocketAddress inetSocketAddress = (InetSocketAddress) address;
                proxyLogMessage.setType(request.getProxy().getType().name());
                proxyLogMessage.setHost(inetSocketAddress.getHostString());
                proxyLogMessage.setPort(inetSocketAddress.getPort() + "");
                logMessage.setProxy(proxyLogMessage);
            }
        }
        request.setRequestLogMessage(logMessage);
        logConfiguration.getLogHandler().logRequest(logMessage);
    }

    public void logResponse(ForestResponse response) {
        final LogConfiguration logConfiguration = request.getLogConfiguration();
        if (!logConfiguration.isLogEnabled() || response.isLogged()) {
            return;
        }
        response.setLogged(true);
        final ResponseLogMessage logMessage = new ResponseLogMessage(response, response.getStatusCode());
        final ForestLogHandler logHandler = logConfiguration.getLogHandler();
        if (logHandler != null) {
            if (logConfiguration.isLogResponseStatus() || logConfiguration.isLogResponseHeaders()) {
                logHandler.logResponseStatus(logMessage);
            }
            if (logConfiguration.isLogResponseContent()) {
                logHandler.logResponseContent(logMessage);
            }
        }
    }

    public OkHttp3Executor(ForestRequest request, OkHttp3ConnectionManager connectionManager, OkHttp3ResponseHandler okHttp3ResponseHandler) {
        this.request = request;
        this.connectionManager = connectionManager;
        this.okHttp3ResponseHandler = okHttp3ResponseHandler;
    }


    protected OkHttpClient getClient(ForestRequest request, LifeCycleHandler lifeCycleHandler) {
        return connectionManager.getClient(request, lifeCycleHandler);
    }

    protected void prepareHeaders(Request.Builder builder) {
        final ForestJsonConverter jsonConverter = request.getConfiguration().getJsonConverter();
        final List<RequestNameValue> headerList = request.getHeaderNameValueList();
        final String contentType = request.getContentType();
        final String contentEncoding = request.getContentEncoding();
        String contentTypeHeaderName = ForestHeader.CONTENT_TYPE;
        String contentEncodingHeaderName = ForestHeader.CONTENT_ENCODING;
        if (headerList != null && !headerList.isEmpty()) {
            for (RequestNameValue nameValue : headerList) {
                final String name = nameValue.getName();
                if (ForestHeader.CONTENT_TYPE.equalsIgnoreCase(name)) {
                    contentTypeHeaderName = name;
                } else if (ForestHeader.CONTENT_ENCODING.equalsIgnoreCase(name)) {
                    contentEncodingHeaderName = name;
                } else {
                    String headerValue = MappingTemplate.getParameterValue(jsonConverter, nameValue.getValue());
                    if (headerValue != null) {
                        builder.addHeader(name, headerValue);
                    }
                }
            }
        }
        if (StringUtils.isNotEmpty(contentType)) {
            builder.addHeader(contentTypeHeaderName, contentType);
        }
        if (StringUtils.isNotEmpty(contentEncoding)) {
            builder.addHeader(contentEncodingHeaderName, contentEncoding);
        }
    }

    protected void prepareMethodAndBody(Request.Builder builder, final LifeCycleHandler lifeCycleHandler) {
        ForestRequestType type = request.getType() == null ? ForestRequestType.GET : request.getType();
        if (type.isNeedBody()) {
            final boolean isExplicitMultipart = request.bodyType() == ForestDataType.MULTIPART
                    || request.mineContentType().isMultipart();
            if (request.body().isEmpty() && !isExplicitMultipart) {
                request.setUploadProgressEnabled(false);
                builder.method(type.name(), EMPTY_REQUEST_BODY);
            } else {
                BODY_BUILDER.buildBody(builder, request, lifeCycleHandler);
            }
        } else {
            request.setUploadProgressEnabled(false);
            builder.method(type.getName(), null);
        }
    }

    /**
     * 显式接管 OkHttp 4 {@code BridgeInterceptor} 的默认透明 GZIP 逻辑：
     * 当用户未手写 {@code Accept-Encoding} 时，关闭解压或配置非 gzip 编码注入 {@code identity}，
     * 开启 gzip 解压且无 {@code Range} 头时显式注入 {@code gzip}（令 OkHttp 关闭 {@code transparentGzip}，
     * 统一交由 Forest 响应层执行 2 字节魔数分流与长度管理）。
     */
    private Request applyDecompressAcceptEncoding(final Request okRequest) {
        if (okRequest.header("Accept-Encoding") != null) {
            return okRequest;
        }
        if (!request.isDecompressResponseGzipEnabled()
                || !GzipUtils.isGzip(request.getDecompressResponseGzipEncoding())) {
            return okRequest.newBuilder().header("Accept-Encoding", "identity").build();
        }
        if (okRequest.header("Range") == null) {
            return okRequest.newBuilder().header("Accept-Encoding", "gzip").build();
        }
        return okRequest;
    }

    private static boolean isPoolAdmissionFailure(final Throwable th) {
        return th instanceof ForestAbortException
                || (th instanceof ForestRuntimeException && th.getCause() instanceof InterruptedException);
    }

    public void execute(final LifeCycleHandler lifeCycleHandler, int retryCount) {
        final Class<?> declaredReturnRawClass = lifeCycleHandler != null
                ? ReflectUtils.toClass(lifeCycleHandler.getResultType())
                : null;
        int currentRetryCount = retryCount;
        // 采用迭代循环替代递归重试，每轮按新请求状态重建 Call 并在重试/重定向前释放当前池槽，杜绝单槽位死锁
        while (true) {
            final OkHttpClient okHttpClient = getClient(request, lifeCycleHandler);
            final URLBuilder urlBuilder = URL_BUILDER;
            final String url = urlBuilder.buildUrl(request);
            final Request.Builder builder = new Request.Builder().url(url);
            prepareMethodAndBody(builder, lifeCycleHandler);
            prepareHeaders(builder);
            final Request okRequest = builder.build();
            // 先基于用户原始请求头输出日志（保持与既有日志快照及 HttpClient 后端对称），再按开关收口 OkHttp 透明 GZIP 行为
            logRequest(currentRetryCount, okRequest, okHttpClient);
            final Request execRequest = applyDecompressAcceptEncoding(okRequest);
            call = okHttpClient.newCall(execRequest);
            final Date startDate = new Date();

            final FixedRequestPool.PoolSlot slot;
            try {
                slot = FixedRequestPool.acquireSlot(request);
            } catch (Throwable admissionEx) {
                // 请求池准入拒绝/排队中断属于本地流控事件，不进入网络重试策略，直接交由生命周期处理
                final ForestResponse errorResponse = responseFactory.createResponse(request, null, lifeCycleHandler, admissionEx, startDate);
                logResponse(errorResponse);
                lifeCycleHandler.handleSyncWithException(request, errorResponse, admissionEx);
                return;
            }

            Response okResponse = null;
            ForestResponse response = null;
            try {
                try {
                    okResponse = call.execute();
                } finally {
                    // 网络调用结束立即归还原池槽位，保证后续 catch 异常重试或 3xx 重定向绝不持槽重入
                    slot.release();
                }
            } catch (Throwable e) {
                if (okResponse != null) {
                    try {
                        okResponse.close();
                    } catch (Throwable closeEx) {
                        MethodLifeCycleHandler.addSuppressedSafe(e, closeEx);
                    }
                }
                response = responseFactory.createResponse(request, null, lifeCycleHandler, e, startDate);
                if (e instanceof IOException && "Canceled".equals(e.getMessage())) {
                    logResponse(response);
                    lifeCycleHandler.handleCanceled(request, response);
                    return;
                }
                if (isPoolAdmissionFailure(e)) {
                    logResponse(response);
                    lifeCycleHandler.handleSyncWithException(request, response, e);
                    return;
                }
                ForestRetryException retryException = new ForestRetryException(
                        e, request, request.getMaxRetryCount(), currentRetryCount);
                try {
                    request.canRetry(response, retryException);
                } catch (Throwable throwable) {
                    response = responseFactory.createResponse(request, null, lifeCycleHandler, throwable, startDate);
                    logResponse(response);
                    lifeCycleHandler.handleSyncWithException(request, response, throwable);
                    return;
                }
                logResponse(response);
                currentRetryCount++;
                continue;
            }

            // 从取得原始 okResponse 起建立每轮终态清理边界，覆盖 createResponse/log/canRetry/onRetry/handleSync 全部路径
            Throwable primaryEx = null;
            boolean retrying = false;
            try {
                response = responseFactory.createResponse(request, okResponse, lifeCycleHandler, null, startDate);
                logResponse(response);

                // 是否重试
                ForestRetryException retryEx = request.canRetry(response);
                if (retryEx != null && retryEx.isNeedRetry() && !retryEx.isMaxRetryCountReached()) {
                    retrying = true;
                    response.abortAndClose();
                    currentRetryCount++;
                    continue;
                }

                // 验证响应
                if (retryEx == null && response.isError()) {
                    ForestNetworkException networkException =
                            new ForestNetworkException(okResponse.message(), okResponse.code(), response);
                    ForestRetryException retryException = new ForestRetryException(
                            networkException, request, request.getRetryCount(), currentRetryCount);
                    boolean shouldRetryOnError = true;
                    try {
                        request.canRetry(response, retryException);
                    } catch (Throwable throwable) {
                        shouldRetryOnError = false;
                        logResponse(response);
                        okHttp3ResponseHandler.handleSync(okResponse, response);
                    }
                    if (shouldRetryOnError) {
                        retrying = true;
                        response.abortAndClose();
                        currentRetryCount++;
                        continue;
                    }
                    return;
                }

                okHttp3ResponseHandler.handleSync(okResponse, response);
                return;
            } catch (Throwable th) {
                primaryEx = th;
                throw th;
            } finally {
                if (!retrying) {
                    if (response == null) {
                        try {
                            okResponse.close();
                        } catch (Throwable closeEx) {
                            if (primaryEx != null) {
                                MethodLifeCycleHandler.addSuppressedSafe(primaryEx, closeEx);
                            }
                        }
                    } else if (!response.isClosed()) {
                        final boolean shouldCloseDownload = DownloadLifeCycle.shouldCloseDownloadResponse(request, declaredReturnRawClass);
                        final boolean shouldCloseStandard = response.isAutoClosable() && !request.isReceiveStream();
                        if (primaryEx != null) {
                            // 任何异常退出（含尚未交付给调用方的 UnclosedResponse/下载错误）均强制关闭释放底层连接
                            try {
                                response.abortAndClose();
                            } catch (Throwable closeEx) {
                                MethodLifeCycleHandler.addSuppressedSafe(primaryEx, closeEx);
                            }
                        } else if (shouldCloseDownload) {
                            if (response.isError()) {
                                response.abortAndClose();
                            } else {
                                response.close();
                            }
                        } else if (shouldCloseStandard) {
                            response.close();
                        }
                    }
                }
            }
        }
    }

    @Override
    public ForestRequest getRequest() {
        return this.request;
    }

    @Override
    public void execute(final LifeCycleHandler lifeCycleHandler) {
        execute(lifeCycleHandler, 0);
    }

    @Override
    public ResponseHandler getResponseHandler() {
        return okHttp3ResponseHandler;
    }

    @Override
    public ForestResponseFactory getResponseFactory() {
        return new OkHttp3ForestResponseFactory();
    }

    @Override
    public void close() {
        if (call != null) {
            call.cancel();
        }
    }



}
