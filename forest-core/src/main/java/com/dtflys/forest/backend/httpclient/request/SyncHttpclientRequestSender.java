package com.dtflys.forest.backend.httpclient.request;

import com.dtflys.forest.backend.AbstractHttpExecutor;
import com.dtflys.forest.backend.ContentType;
import com.dtflys.forest.backend.httpclient.conn.HttpclientConnectionManager;
import com.dtflys.forest.backend.httpclient.response.HttpclientForestResponseFactory;
import com.dtflys.forest.backend.httpclient.response.HttpclientResponseHandler;
import com.dtflys.forest.exceptions.ForestAbortException;
import com.dtflys.forest.exceptions.ForestNetworkException;
import com.dtflys.forest.exceptions.ForestRetryException;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.handler.LifeCycleHandler;
import com.dtflys.forest.http.ForestCookies;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.http.ForestResponseFactory;
import com.dtflys.forest.lifecycles.file.DownloadLifeCycle;
import com.dtflys.forest.logging.LogConfiguration;
import com.dtflys.forest.logging.ForestLogHandler;
import com.dtflys.forest.logging.ResponseLogMessage;
import com.dtflys.forest.pool.FixedRequestPool;
import com.dtflys.forest.reflection.MethodLifeCycleHandler;
import com.dtflys.forest.utils.ReflectUtils;
import org.apache.http.HttpResponse;
import org.apache.http.client.HttpClient;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpRequestBase;
import org.apache.http.client.methods.HttpUriRequest;
import org.apache.http.client.protocol.HttpClientContext;
import org.apache.http.protocol.BasicHttpContext;
import org.apache.http.protocol.HttpContext;

import java.util.Date;

/**
 * @author gongjun[jun.gong@thebeastshop.com]
 * @since 2017-05-19 20:16
 */
public class SyncHttpclientRequestSender extends AbstractHttpclientRequestSender {

    private HttpClient client;

    public SyncHttpclientRequestSender(HttpclientConnectionManager connectionManager, ForestRequest request) {
        super(connectionManager, request);
    }

    protected HttpClient getHttpClient(LifeCycleHandler lifeCycleHandler) {
        final HttpClient client = connectionManager.getHttpClient(request, lifeCycleHandler);
        return client;
    }

    public void logResponse(ForestResponse response) {
        final LogConfiguration logConfiguration = request.getLogConfiguration();
        if (!request.isLogEnabled() || response.isLogged()) {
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


    private static boolean isPoolAdmissionFailure(final Throwable th) {
        return th instanceof ForestAbortException
                || (th instanceof ForestRuntimeException && th.getCause() instanceof InterruptedException);
    }

    @Override
    public void sendRequest(
            ForestRequest request, AbstractHttpExecutor executor,
            HttpclientResponseHandler responseHandler,
            HttpUriRequest httpRequest, LifeCycleHandler lifeCycleHandler,
            Date startDate) {
        if (sendSingleAttempt(request, executor, responseHandler, httpRequest, lifeCycleHandler, startDate)) {
            executor.execute(lifeCycleHandler);
        }
    }

    /**
     * 执行单轮 HttpClient 请求并完整管理本轮请求池槽位与响应关闭；返回 {@code true} 表示已释放本轮槽位并应由外层执行器重建下一轮重试
     */
    public boolean sendSingleAttempt(
            ForestRequest request, AbstractHttpExecutor executor,
            HttpclientResponseHandler responseHandler,
            HttpUriRequest httpRequest, LifeCycleHandler lifeCycleHandler,
            Date startDate) {
        HttpContext httpContext = new BasicHttpContext();
        httpContext.setAttribute("REQUEST", request);
        HttpClientContext httpClientContext = HttpClientContext.adapt(httpContext);
        client = getHttpClient(lifeCycleHandler);
        logRequest(request.getCurrentRetryCount(), (HttpRequestBase) httpRequest, client);

        final FixedRequestPool.PoolSlot slot;
        try {
            slot = FixedRequestPool.acquireSlot(request);
        } catch (Throwable admissionEx) {
            // 请求池准入拒绝/排队中断属于本地流控事件，不触发自动重试，直接走生命周期错误通道
            final ForestResponse errorResponse = new HttpclientForestResponseFactory()
                    .createResponse(request, null, lifeCycleHandler, admissionEx, startDate);
            logResponse(errorResponse);
            lifeCycleHandler.handleSyncWithException(request, errorResponse, admissionEx);
            return false;
        }

        final Class<?> declaredReturnRawClass = lifeCycleHandler != null
                ? ReflectUtils.toClass(lifeCycleHandler.getResultType())
                : null;
        HttpResponse httpResponse = null;
        ForestResponse response = null;
        Throwable primaryEx = null;
        boolean retrying = false;
        boolean redirected = false;
        try {
            try {
                httpResponse = client.execute(httpRequest, httpClientContext);
            } catch (Throwable e) {
                if (httpResponse instanceof CloseableHttpResponse) {
                    try {
                        ((CloseableHttpResponse) httpResponse).close();
                    } catch (Throwable closeEx) {
                        MethodLifeCycleHandler.addSuppressedSafe(e, closeEx);
                    }
                    httpResponse = null;
                }
                response = new HttpclientForestResponseFactory()
                        .createResponse(request, null, lifeCycleHandler, e, startDate);
                if (httpRequest.isAborted()) {
                    logResponse(response);
                    lifeCycleHandler.handleCanceled(request, response);
                    return false;
                }
                if (isPoolAdmissionFailure(e)) {
                    logResponse(response);
                    lifeCycleHandler.handleSyncWithException(request, response, e);
                    return false;
                }
                ForestRetryException retryException = new ForestRetryException(
                        e, request, request.getRetryCount(), request.getCurrentRetryCount());
                try {
                    request.canRetry(response, retryException);
                } catch (Throwable throwable) {
                    response = new HttpclientForestResponseFactory()
                            .createResponse(request, null, lifeCycleHandler, throwable, startDate);
                    logResponse(response);
                    lifeCycleHandler.handleSyncWithException(request, response, e);
                    return false;
                }
                logResponse(response);
                retrying = true;
                return true;
            }

            // 每轮独立创建响应工厂，防止旧响应缓存跨重试污染
            final ForestResponseFactory forestResponseFactory = new HttpclientForestResponseFactory();
            response = forestResponseFactory.createResponse(request, httpResponse, lifeCycleHandler, null, startDate);
            logResponse(response);

            // 检查是否重试
            ForestRetryException retryEx = request.canRetry(response);
            if (retryEx != null && retryEx.isNeedRetry() && !retryEx.isMaxRetryCountReached()) {
                retrying = true;
                response.abortAndClose();
                return true;
            }

            // 检查响应是否失败
            if (retryEx == null && response.isError()) {
                ForestNetworkException networkException =
                        new ForestNetworkException("", response.getStatusCode(), response);
                ForestRetryException retryException = new ForestRetryException(
                        networkException, request, request.getRetryCount(), request.getCurrentRetryCount());
                boolean shouldRetryOnError = true;
                try {
                    request.canRetry(response, retryException);
                } catch (Throwable throwable) {
                    shouldRetryOnError = false;
                }
                if (shouldRetryOnError) {
                    retrying = true;
                    response.abortAndClose();
                    return true;
                }
                responseHandler.handleSync(httpResponse, response);
                return false;
            }

            // 有效 3xx 自动重定向：先在 redirectionRequest() 中关闭旧响应并立即释放当前池槽，再保存本跳 Set-Cookie 并执行下一跳
            if (request.isAutoRedirection() && response.isRedirection()) {
                final ForestRequest redirectionRequest = response.redirectionRequest();
                if (redirectionRequest != null) {
                    redirected = true;
                    slot.release();
                    if (!response.getCookies().isEmpty()) {
                        lifeCycleHandler.handleSaveCookie(request, new ForestCookies(response.getCookies()));
                    }
                    redirectionRequest.execute(request.getBackend(), lifeCycleHandler);
                    return false;
                }
            }

            // 与 OkHttp3 后端保持一致：不再强行二次包装自定义异常，原样透传拦截器/回调异常
            responseHandler.handleSync(httpResponse, response);
            return false;
        } catch (Throwable th) {
            primaryEx = th;
            throw th;
        } finally {
            try {
                if (!retrying && !redirected) {
                    if (response == null && httpResponse instanceof CloseableHttpResponse) {
                        try {
                            ((CloseableHttpResponse) httpResponse).close();
                        } catch (Throwable closeEx) {
                            if (primaryEx != null) {
                                MethodLifeCycleHandler.addSuppressedSafe(primaryEx, closeEx);
                            }
                        }
                    } else if (response != null && !response.isClosed()) {
                        final ContentType responseContentType = response.getContentType();
                        final boolean responseStream = responseContentType != null && responseContentType.isStream();
                        final boolean shouldCloseDownload = DownloadLifeCycle.shouldCloseDownloadResponse(request, declaredReturnRawClass);
                        final boolean shouldCloseStandard = response.isAutoClosable() && !request.isReceiveStream() && !responseStream;
                        if (primaryEx != null) {
                            // 任何异常退出路径均优先快速中止并关闭响应，避免连接泄漏或排空未消费大文件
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
            } finally {
                // 无论正常完成、重试、重定向或异常退出，严格幂等释放本轮占用的原池槽位
                slot.release();
            }
        }
    }

}
