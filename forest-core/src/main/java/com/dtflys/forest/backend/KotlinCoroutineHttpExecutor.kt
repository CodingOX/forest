package com.dtflys.forest.backend

import com.dtflys.forest.config.ForestConfiguration
import com.dtflys.forest.handler.LifeCycleHandler
import com.dtflys.forest.http.ForestFuture
import com.dtflys.forest.http.ForestRequest
import com.dtflys.forest.http.ForestResponse
import com.dtflys.forest.http.ForestResponseFactory
import com.dtflys.forest.logging.MdcContextUtils
import com.dtflys.forest.reflection.MethodLifeCycleHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.util.concurrent.CompletableFuture

/**
 * Forest异步携程请求执行器
 * @author CHMing
 * @since 1.5.23
 **/
class KotlinCoroutineHttpExecutor (

    protected val configuration: ForestConfiguration,

    /**
     * Forest同步请求执行器
     */
    protected val syncExecutor: HttpExecutor,

    /**
     * Forest响应对象处理器
     */
    protected val handler: ResponseHandler<Any>
) : HttpExecutor {

    override fun getRequest(): ForestRequest<Any> = syncExecutor.request

    override fun execute(lifeCycleHandler: LifeCycleHandler?) {
        var activeChannel = channel
        if (activeChannel == null) {
            // 与 companion 的 @Synchronized 保持同一把锁，结合 @Volatile 修复 DCL 并发初始化
            synchronized(Companion) {
                activeChannel = channel
                if (activeChannel == null) {
                    activeChannel = Channel(configuration.maxAsyncQueueSize ?: DEFAULT_MAX_COROUTINE_SIZE)
                    channel = activeChannel
                }
            }
        }
        val capturedMdc = MdcContextUtils.capture()
        val future: CompletableFuture<ForestResponse<Any>> = CompletableFuture()
        val forestFuture: ForestFuture<Any> = ForestFuture(request, future)
        handler.handleFuture(request, forestFuture)

        activeChannel?.runBlock {
            val previousMdc = MdcContextUtils.apply(capturedMdc)
            try {
                syncExecutor.execute(lifeCycleHandler)
                val res: ForestResponse<Any>? = if (lifeCycleHandler is MethodLifeCycleHandler<*>) {
                    lifeCycleHandler.response as ForestResponse<Any>
                } else null
                future.complete(res)
            } catch (ex: Throwable) {
                // 异常通过 future 向上传递，不再二次抛给 Dispatchers.IO 未捕获异常处理器
                future.completeExceptionally(ex)
            } finally {
                MdcContextUtils.restore(previousMdc)
            }
        }
    }

    override fun getResponseHandler(): ResponseHandler<Any> = handler

    override fun getResponseFactory(): ForestResponseFactory<*> = syncExecutor.responseFactory

    override fun close() {

    }

    companion object {

        const val DEFAULT_MAX_COROUTINE_SIZE = 200

        @Volatile
        var channel: Channel<Any>? = null

        /**
         * 关闭异步请求线程池
         *
         * @since 1.5.23
         */
        @Synchronized
        fun closePool() {
            channel?.close()
        }


        /**
         * 重启异步请求线程池
         *
         * @since 1.5.23
         */
        @Synchronized
        fun restartPool() {
            channel?.close()
            channel = null
        }
    }
}

fun Channel<Any>.runBlock(block: suspend CoroutineScope.() -> Unit) {
    CoroutineScope(Dispatchers.Unconfined).launch {
        send(0)
        CoroutineScope(Dispatchers.IO).launch {
            try {
                block()
            } finally {
                // 无论业务/回调是否抛出异常，必须归还 channel 并发名额，防止累积耗尽后永久挂起
                receive()
            }
        }
    }
}
