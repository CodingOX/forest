package com.dtflys.forest.backend;

import com.dtflys.forest.config.AsyncThreadPools;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.handler.LifeCycleHandler;
import com.dtflys.forest.http.ForestFuture;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.http.ForestResponseFactory;
import com.dtflys.forest.logging.MdcContextUtils;
import com.dtflys.forest.reflection.MethodLifeCycleHandler;

import java.util.Date;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Forest异步请求执行器
 *
 * @author gongjun [dt_flys@hotmail.com]
 * @since 1.5.12
 */
public class AsyncHttpExecutor<T> implements HttpExecutor {

    protected final ForestConfiguration configuration;

    /**
     * Forest同步请求执行器
     */
    protected final HttpExecutor syncExecutor;

    /**
     * Forest响应对象处理器
     */
    protected final ResponseHandler responseHandler;




    /**
     * 获取最大异步线程数
     *
     * @return 最大异步线程数
     */
    public static int getMaxAsyncThreadSize() {
        return getMaxAsyncThreadSize(ForestConfiguration.configuration());
    }

    /**
     * 获取最大异步线程数
     *
     * @param configuration Forest配置对象
     * @return 最大异步线程数
     */
    public static int getMaxAsyncThreadSize(ForestConfiguration configuration) {
        final ThreadPoolExecutor pool = AsyncThreadPools.get(configuration);
        if (pool == null) {
            return -1;
        }
        return pool.getMaximumPoolSize();
    }


    /**
     * 获取异步线程池大小
     *
     * @return 异步线程池大小
     * @since 1.5.29
     */
    public static int getAsyncThreadSize() {
        return getAsyncThreadSize(ForestConfiguration.configuration());
    }

    /**
     * 获取异步线程池大小
     *
     * @param configuration Forest配置对象
     * @return 异步线程池大小
     * @since 1.5.29
     */
    public static int getAsyncThreadSize(ForestConfiguration configuration) {
        final ThreadPoolExecutor pool = AsyncThreadPools.get(configuration);
        if (pool == null) {
            return -1;
        }
        return pool.getPoolSize();
    }


    public AsyncHttpExecutor(ForestConfiguration configuration, HttpExecutor syncExecutor, ResponseHandler responseHandler) {
        this.configuration = configuration;
        this.syncExecutor = syncExecutor;
        this.responseHandler = responseHandler;
    }

    public static class AsyncTask<T> implements Supplier<ForestResponse<T>> {

        private final HttpExecutor executor;

        private final LifeCycleHandler lifeCycleHandler;

        private final Map<String, String> mdcContext;

        public AsyncTask(HttpExecutor executor, LifeCycleHandler lifeCycleHandler) {
            this(executor, lifeCycleHandler, MdcContextUtils.capture());
        }

        public AsyncTask(HttpExecutor executor, LifeCycleHandler lifeCycleHandler, Map<String, String> mdcContext) {
            this.executor = executor;
            this.lifeCycleHandler = lifeCycleHandler;
            this.mdcContext = mdcContext;
        }

        public LifeCycleHandler getLifeCycleHandler() {
            return lifeCycleHandler;
        }


        @Override
        public ForestResponse get() {
            // 透传提交线程的 SLF4J MDC 上下文，并在 finally 恢复原线程上下文（兼顾线程池复用与 CallerRunsPolicy）
            final Map<String, String> previousMdc = MdcContextUtils.apply(mdcContext);
            try {
                executor.execute(lifeCycleHandler);
                if (lifeCycleHandler instanceof MethodLifeCycleHandler) {
                    final Object result = ((MethodLifeCycleHandler<?>) lifeCycleHandler).getResponse();
                    return (ForestResponse) result;
                }
                return null;
            } finally {
                MdcContextUtils.restore(previousMdc);
            }
        }
    }

    @Override
    public ForestRequest getRequest() {
        return syncExecutor.getRequest();
    }

    @Override
    public void execute(LifeCycleHandler lifeCycleHandler) {
        final ThreadPoolExecutor pool = AsyncThreadPools.getOrCreate(configuration);
        final AsyncTask<T> task = new AsyncTask<>(syncExecutor, lifeCycleHandler);
        final CompletableFuture<ForestResponse<T>> future = CompletableFuture.supplyAsync(task, pool);
        future.exceptionally(ex -> {
            // 仅在底层同步执行尚未进入 handleSyncWithException（response 为空）时兜底转交，避免线程池异常静默丢失或重复触发 onError
            if (lifeCycleHandler instanceof MethodLifeCycleHandler
                    && ((MethodLifeCycleHandler<?>) lifeCycleHandler).getResponse() != null) {
                return null;
            }
            final Throwable cause = ex instanceof CompletionException && ex.getCause() != null
                    ? ex.getCause() : ex;
            final Map<String, String> previousMdc = MdcContextUtils.apply(task.mdcContext);
            try {
                final ForestResponse<T> errorResponse = syncExecutor.getResponseFactory()
                        .createResponse(getRequest(), null, lifeCycleHandler, cause, new Date());
                lifeCycleHandler.handleSyncWithException(getRequest(), errorResponse, cause);
            } finally {
                MdcContextUtils.restore(previousMdc);
            }
            return null;
        });
        final ForestFuture<T> forestFuture = new ForestFuture<>(getRequest(), future);
        responseHandler.handleFuture(getRequest(), forestFuture);
    }

    @Override
    public ResponseHandler getResponseHandler() {
        return responseHandler;
    }

    @Override
    public ForestResponseFactory getResponseFactory() {
        return syncExecutor.getResponseFactory();
    }

    @Override
    public void close() {

    }

    /**
     * 关闭异步请求线程池
     *
     * @since 1.5.23
     */
    public static synchronized void closePool() {
        final ThreadPoolExecutor pool = AsyncThreadPools.get(ForestConfiguration.configuration());
        if (pool != null) {
            pool.shutdown();
        }
    }

}



