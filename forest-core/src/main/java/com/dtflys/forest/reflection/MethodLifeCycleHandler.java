package com.dtflys.forest.reflection;

import com.dtflys.forest.callback.*;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.converter.ForestEncoder;
import com.dtflys.forest.exceptions.ForestConvertException;
import com.dtflys.forest.exceptions.ForestHandlerException;
import com.dtflys.forest.exceptions.ForestNetworkException;
import com.dtflys.forest.exceptions.ForestRetryException;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.handler.LifeCycleHandler;
import com.dtflys.forest.handler.ResultHandler;
import com.dtflys.forest.http.ForestCookie;
import com.dtflys.forest.http.ForestCookies;
import com.dtflys.forest.http.ForestFuture;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.http.Res;
import com.dtflys.forest.http.UnclosedResponse;
import com.dtflys.forest.interceptor.ResponseResult;
import com.dtflys.forest.interceptor.ResponseResultStatus;
import com.dtflys.forest.interceptor.ResponseSuccess;
import com.dtflys.forest.logging.ForestLogger;
import com.dtflys.forest.logging.MdcContextUtils;
import com.dtflys.forest.retryer.ForestRetryer;
import com.dtflys.forest.utils.ForestProgress;
import com.dtflys.forest.utils.ReflectUtils;

import javax.security.auth.login.Configuration;
import java.io.UncheckedIOException;
import java.lang.reflect.Type;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

/**
 * 请求方法生命周期处理器
 * @author gongjun[jun.gong@thebeastshop.com]
 * @since 2017-05-19 17:00
 */
public class MethodLifeCycleHandler<T> implements LifeCycleHandler {

    private Type resultType;

    private Class resultRawClass;

    private Type onSuccessClassGenericType;

    private static final ForestLogger log = ForestLogger.getLogger(MethodLifeCycleHandler.class);

    private static final ResultHandler RESULT_HANDLER = new ResultHandler();

    private volatile ForestResponse<T> response;

    private volatile T resultData;

    /**
     * 异步调用返回给提交线程的 Future 独立槽位，避免与工作线程写入业务 resultData 产生竞态覆盖
     */
    private volatile Object futureResult;


    public MethodLifeCycleHandler(final Type resultType, final Type onSuccessClassGenericType) {
        this.onSuccessClassGenericType = onSuccessClassGenericType;
        this.resultType = ReflectUtils.toType(resultType);
        this.resultRawClass = ReflectUtils.toClass(resultType);
    }


    @Override
    public Object handleSync(final ForestRequest request, final ForestResponse response) {
        return handleSyncWithException(request, response, null);
    }

    /**
     * 安全附加次生异常，防止自抑制抛出 IllegalArgumentException
     */
    public static void addSuppressedSafe(final Throwable primary, final Throwable secondary) {
        if (primary != null && secondary != null && secondary != primary) {
            primary.addSuppressed(secondary);
        }
    }

    private boolean isResponseReturnType() {
        return resultRawClass != null && Res.class.isAssignableFrom(resultRawClass);
    }

    @Override
    public Object handleSyncWithException(final ForestRequest request, final ForestResponse response, final Throwable ex) {
        this.response = response;
        Throwable primaryException = null;
        try {
            Object resultData = null;
            final ResponseResult responseResult = handleResponse(request, response);
            final ResponseSuccess responseSuccess = responseResult instanceof ResponseSuccess ? (ResponseSuccess) responseResult : null;
            ResponseResultStatus status = responseResult.getStatus();
            if (ResponseResultStatus.PROCEED == status) {
                status = response.isSuccess() ? ResponseResultStatus.SUCCESS : ResponseResultStatus.ERROR;
            }
            if (ResponseResultStatus.SUCCESS == status) {
                final Optional<?> resultOpt = responseSuccess != null ? responseSuccess.getResult() : null;
                resultData = handleResultType(resultOpt, request, response, resultType, resultRawClass);
                handleSuccess(resultData, resultOpt, request, response);
                if (UnclosedResponse.class.isAssignableFrom(resultRawClass)) {
                    resultData = response;
                } else if (isResponseReturnType()) {
                    // Res / ForestResponse 包装返回类型直接返回响应包装，不误解包为内部 DTO
                    resultData = response;
                } else if (!Future.class.isAssignableFrom(resultRawClass)
                        || request.isDownloadFile()) {
                    resultData = response.getResult();
                }
            } else if (ResponseResultStatus.ERROR == status) {
                if (ex != null) {
                    resultData = handleError(request, response, ex);
                } else {
                    resultData = handleError(request, response);
                }
            }
            handleResult(resultData);
            if (isResponseReturnType()) {
                if (!(resultData instanceof Res)) {
                    response.setResult(resultData);
                    resultData = response;
                }
                handleResult(resultData);
                return resultData;
            }
            return resultData;
        } catch (Throwable th) {
            if (response != null && response.getException() == null) {
                response.setException(th);
            }
            if (isResponseReturnType()) {
                // 响应包装返回类型：严禁调用 response.getResult() 或覆写 result（避免流被提前消费或错误回退 String 导致 ClassCastException）
                if (response != null && response.hasResultConversionException() && request.isLogEnabled()) {
                    log.error("[Forest] Failed to convert response to target type '{}': {}", resultType, th.getMessage(), th);
                }
                handleResult(response);
                return response;
            } else {
                // 普通返回类型：直接透传原始业务/网络异常，不再调用 response.getResult() 防止被二次转换异常覆盖
                primaryException = th;
                throw th;
            }
        } finally {
            try {
                request.getInterceptorChain().afterExecute(request, response);
            } catch (Throwable afterEx) {
                if (primaryException != null) {
                    addSuppressedSafe(primaryException, afterEx);
                } else if (isResponseReturnType() && response != null && response.getException() != null) {
                    addSuppressedSafe(response.getException(), afterEx);
                    if (request.isLogEnabled()) {
                        log.error("[Forest] Exception in afterExecute: {}", afterEx.getMessage(), afterEx);
                    }
                } else {
                    throw afterEx;
                }
            }
        }
    }

    @Override
    public Object handleResultType(final ForestRequest request, final ForestResponse response) {
        return handleResultType(request, response, resultType, resultRawClass);
    }

    @Override
    public Object handleResultType(Optional<?> resultOpt, ForestRequest request, ForestResponse response, Type resultType, Class resultClass) {
        this.response = response;
        final Object resultData = RESULT_HANDLER.getResult(resultOpt, request, response, resultType, resultClass);
        // 下载场景在 handleSuccess 中才执行真实文件落盘与转换，此处不写入占位 null 避免遮蔽后续转换失败标记
        if (!request.isDownloadFile() && !(resultData instanceof Res)) {
            response.setResult(resultData);
        }
        this.resultData = (T) resultData;
        return resultData;
    }


    @Override
    public synchronized Object handleResultType(final ForestRequest request, final ForestResponse response, final Type resultType, final Class resultClass) {
        this.response = response;
        final Object resultData = RESULT_HANDLER.getResult(null, request, response, resultType, resultClass);
        if (!request.isDownloadFile() && !(resultData instanceof Res)) {
            response.setResult(resultData);
        }
        this.resultData = (T) resultData;
        return resultData;
    }

    private void handleSaveCookie(final ForestRequest request, final ForestResponse response) {
        final List<ForestCookie> cookieList = response.getCookies();
        if (cookieList != null && cookieList.size() > 0) {
            final ForestCookies cookies = new ForestCookies(response.getCookies());
            handleSaveCookie(request, cookies);
        }
    }

    @Override
    public ResponseResult handleResponse(ForestRequest request, ForestResponse response) {
        this.response = response;
        handleSaveCookie(request, response);
        ResponseResult result = request.getInterceptorChain().onResponse(request, response);
        if (result != null
                && (ResponseResultStatus.ERROR.equals(result.getStatus())
                || ResponseResultStatus.SUCCESS.equals(result.getStatus()))) {
            return result;
        }
        final OnResponse onResponse = request.getOnResponse();
        if (onResponse != null) {
            result = onResponse.onResponse(request, response);
        }
        return result;
    }


    @Override
    public void handleSuccess(final Object resultData, final Optional<?> resultOpt, final ForestRequest request, final ForestResponse response) {
        request.getInterceptorChain().onSuccess(resultData, request, response);
        final OnSuccess onSuccess = request.getOnSuccess();
        if (onSuccess != null) {
            final Class<?> onSuccessClass = ReflectUtils.toClass(onSuccessClassGenericType);
            if (Object.class == onSuccessClass) {
                final Object result = resultOpt != null ? resultOpt.orElse(null) : RESULT_HANDLER.getResult(
                        resultOpt, request, response, String.class, String.class);
                onSuccess.onSuccess(result, request, response);
            } else {
                final Object result = RESULT_HANDLER.getResult(
                        resultOpt, request, response, onSuccessClassGenericType, onSuccessClass);
                onSuccess.onSuccess(result, request, response);
            }
        }
    }

    @Override
    public void handleInvokeMethod(final ForestRequest request, final ForestMethod method, final Object[] args) {
        request.getInterceptorChain().onInvokeMethod(request, method, args);
    }

    @Override
    public Object handleError(final ForestRequest request, final ForestResponse response) {
        handleSaveCookie(request, response);
        final ForestNetworkException networkException = new ForestNetworkException(
                "", response.getStatusCode(), response);
        return handleError(request, response, networkException);
    }

    @Override
    public Object handleError(final ForestRequest request, final ForestResponse response, final Throwable ex) {
        this.response = response;
        handleSaveCookie(request, response);
        ForestRuntimeException e = null;
        if (ex instanceof ForestRuntimeException) {
            e = (ForestRuntimeException) ex;
        }
        else {
            e = new ForestRuntimeException(ex);
        }
        request.getInterceptorChain().onError(e, request, response);
        Object resultData = null;
        final OnError onError = request.getOnError();
        if (onError != null) {
            onError.onError(e, request, response);
            // 响应包装类型直接返回 response，不提前消费流或强行反序列化错误体
            if (isResponseReturnType()) {
                return response;
            }
            // 流式请求不得在 onError 后隐式消费底层流
            if (request.isReceiveStream()) {
                return response.hasResult() ? response.getResult() : null;
            }
            if (resultRawClass != null && (void.class.equals(resultRawClass) || Void.class.equals(resultRawClass))) {
                return null;
            }
            Throwable convertEx = null;
            if (response.hasResult()) {
                resultData = response.getResult();
            } else {
                try {
                    resultData = response.getResult();
                } catch (ForestHandlerException | ForestConvertException exConvert) {
                    convertEx = exConvert;
                    if (request.isLogEnabled()) {
                        log.error("[Forest] Failed to convert error response body to '{}': {}", resultType, exConvert.getMessage(), exConvert);
                    }
                    resultData = null;
                }
            }
            if (resultRawClass != null && Optional.class.isAssignableFrom(resultRawClass) && resultData == null) {
                return Optional.empty();
            }
            // 非 void 基本类型不可返回 null（否则动态代理拆箱触发 NPE），统一透传原始错误
            if (resultRawClass != null && resultRawClass.isPrimitive() && !void.class.equals(resultRawClass) && resultData == null) {
                addSuppressedSafe(e, convertEx);
                throw e;
            }
            return resultData;
        }
        else {
            throw e;
        }
    }

    @Override
    public byte[] handleBodyEncode(final ForestRequest request, final ForestEncoder encoder, final byte[] encodedData) {
        return request.getInterceptorChain().onBodyEncode(request, encoder, encodedData);
    }

    @Override
    public void handleCanceled(final ForestRequest request, final ForestResponse response) {
        this.response = response;
        request.getInterceptorChain().onCanceled(request, response);
        if (request.getOnCanceled() != null) {
            request.getOnCanceled().onCanceled(request, response);
        }
    }

    @Override
    public void handleProgress(final ForestRequest request, final ForestProgress progress) {
        request.getInterceptorChain().onProgress(progress);
        final OnProgress onProgress = request.getOnProgress();
        if (onProgress != null) {
            onProgress.onProgress(progress);
        }
    }

    @Override
    public void handleLoadCookie(final ForestRequest request, final ForestCookies cookies) {
        final ForestConfiguration configuration = request.getConfiguration();
        if (request.isAutoCookieSaveAndLoadEnabled()) {
            configuration.getCookieStorage().load(request, request.url(), cookies);
        }
        request.getInterceptorChain().onLoadCookie(request, cookies);
        final OnLoadCookie onLoadCookie = request.getOnLoadCookie();
        if (onLoadCookie != null) {
            onLoadCookie.onLoadCookie(request, cookies);
        }
         
    }

    @Override
    public void handleSaveCookie(final ForestRequest request, final ForestCookies cookies) {
        request.getInterceptorChain().onSaveCookie(request, cookies);
        final OnSaveCookie onSaveCookie = request.getOnSaveCookie();
        if (onSaveCookie != null) {
            onSaveCookie.onSaveCookie(request, cookies);
        }
        final ForestConfiguration configuration = request.getConfiguration();
        if (request.isAutoCookieSaveAndLoadEnabled()) {
            configuration.getCookieStorage().save(request, cookies);
        }
    }

    @Override
    public Object handleResult(final Object resultData) {
        this.resultData = (T) resultData;
        return resultData;
    }

    @Override
    public Object handleFuture(final ForestRequest request, final Future resultData) {
        if (resultData == null) {
            return null;
        }
        if  (CompletableFuture.class.isAssignableFrom(resultRawClass)) {
            if (resultData instanceof CompletableFuture) {
                this.futureResult = resultData;
                this.resultData = (T) resultData;
            } else if (resultData instanceof ForestFuture) {
                Type[] argTypes = ReflectUtils.toParameterizedType(resultType).getActualTypeArguments();
                if (argTypes.length == 0) {
                    this.futureResult = ((ForestFuture<?>) resultData).toCompletableFuture();
                } else {
                    this.futureResult = ((ForestFuture<?>) resultData).toCompletableFuture(argTypes[0]);
                }
                this.resultData = (T) this.futureResult;
            } else if (resultData instanceof Future) {
                this.futureResult = CompletableFuture.supplyAsync(MdcContextUtils.wrapSupplier(() -> {
                    try {
                        return resultData.get();
                    } catch (InterruptedException | ExecutionException e) {
                        throw new ForestRuntimeException(e);
                    }
                }));
                this.resultData = (T) this.futureResult;
            }

            return this.futureResult;
        }
        if (Future.class.isAssignableFrom(resultRawClass)) {
            this.futureResult = resultData;
            this.resultData = (T) resultData;
            return resultData;
        }
        return null;
    }

    public ForestResponse<T> getResponse() {
        return response;
    }

    @Override
    public Type getResultType() {
        return resultType;
    }

    public Class getResultRawClass() {
        return resultRawClass;
    }

    public T getResultData() {
        // 声明返回 Future 时始终优先返回独立 futureResult 槽位，避免被异步工作线程写入的业务结果覆盖
        if (resultRawClass != null && Future.class.isAssignableFrom(resultRawClass) && futureResult != null) {
            return (T) futureResult;
        }
        return resultData;
    }

    public void setResultType(final Type resultType) {
        this.resultType = ReflectUtils.toType(resultType);
        this.resultRawClass = ReflectUtils.toClass(resultType);
    }

    public void setResultRawClass(final Class resultRawClass) {
        this.resultRawClass = resultRawClass;
    }

    public void setOnSuccessClassGenericType(final Type onSuccessClassGenericType) {
        this.onSuccessClassGenericType = onSuccessClassGenericType;
    }

    @Override
    public Type getOnSuccessClassGenericType() {
        return onSuccessClassGenericType;
    }
}
