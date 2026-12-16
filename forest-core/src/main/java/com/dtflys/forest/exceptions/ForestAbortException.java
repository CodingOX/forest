package com.dtflys.forest.exceptions;

import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.pool.ForestRequestPool;

/**
 * Forest请求中断异常
 *
 * @author gongjun [dt_flys@hotmail.com]
 * @since 1.5.22
 */
public class ForestAbortException extends ForestPoolException {


    private final ForestRequestPool pool;

    public ForestAbortException(ForestRequest request, ForestRequestPool pool) {
        this(request, pool, request.route().getRequestCount().get());
    }

    /**
     * 使用池内当前路由活动数快照构造拒绝异常，避免跨池场景下全局路由计数与池级限额信息不一致
     */
    public ForestAbortException(ForestRequest request, ForestRequestPool pool, int routeRequestCount) {
        super(request, "[Forest] Request was rejected from pool: [max pool size = " + pool.getMaxPoolSize() +
                ", running size = " + pool.getRunningPoolSize() +
                ", max route requests = " + pool.getMaxPoolSizePerRoute() +
                ", route requests = " + routeRequestCount +
                ", max queue size = " + pool.getMaxQueueSize() +
                ", queue size = " + pool.getQueueSize() + "]");
        this.pool = pool;
    }

    public ForestRequestPool getPool() {
        return pool;
    }
}
