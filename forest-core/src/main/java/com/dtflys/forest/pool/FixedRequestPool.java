package com.dtflys.forest.pool;


import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.exceptions.ForestAbortException;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestRoute;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 固定大小请求池
 * <p>使用 {@link ReentrantLock} + {@link Condition} 替代对象监视器 {@code synchronized/wait}（避免请求池等待期间产生虚拟线程 Pinning 及 10ms 轮询），
 * 并在池锁内按稳定路由键独立维护准入计数，彻底解决跨池永久等待、LRU 路由缓存淘汰绕过限额以及高并发计数变负问题。</p>
 *
 * @author gongjun [dt_flys@hotmail.com]
 * @since 1.5.22
 */
public class FixedRequestPool implements ForestRequestPool {
    private volatile Integer maxPoolSize;

    private volatile Integer maxPoolSizePerRoute;

    private volatile Integer maxQueueSize;

    private final ReentrantLock lock = new ReentrantLock();

    /**
     * 非公平条件队列：有槽位释放时通过 signalAll 唤醒等待线程重新竞争准入
     */
    private final Condition available = lock.newCondition();

    private final AtomicInteger runningPoolSize = new AtomicInteger(0);

    private int runningCount = 0;

    private int waitingCount = 0;

    /**
     * 池内按稳定路由键（host:port）维护的活跃请求数，归零即移除，不依赖全局 ForestRoutes LRU 缓存对象身份
     */
    private final Map<String, Integer> routeCounts = new HashMap<>();

    /**
     * 兼容旧版 awaitRequest(request)/finish(request) 公开 API 的占槽登记表，空栈立即移除防止强引用泄漏
     */
    private final IdentityHashMap<ForestRequest, Deque<Permit>> legacyPermits = new IdentityHashMap<>();

    /**
     * 执行级占槽凭证：强绑定所属池实例、占槽时的稳定路由键与路由统计对象，物理杜绝跨池错释放与重复扣减
     */
    public static final class Permit {
        private final FixedRequestPool owner;
        private final String routeKey;
        private final ForestRoute route;
        private boolean released;

        private Permit(FixedRequestPool owner, String routeKey, ForestRoute route) {
            this.owner = owner;
            this.routeKey = routeKey;
            this.route = route;
        }

        public void release() {
            owner.release(this);
        }
    }

    /**
     * 统一槽位句柄：对精确 {@link FixedRequestPool} 走执行级 {@link Permit}，对自定义池或 {@link FixedRequestPool} 子类保留原有公开接口委派
     */
    public static final class PoolSlot {
        private final Permit permit;
        private final ForestRequestPool customPool;
        private final ForestRequest request;
        private boolean released;

        private PoolSlot(Permit permit) {
            this.permit = permit;
            this.customPool = null;
            this.request = null;
        }

        private PoolSlot(ForestRequestPool customPool, ForestRequest request) {
            this.permit = null;
            this.customPool = customPool;
            this.request = request;
        }

        public void release() {
            if (released) {
                return;
            }
            released = true;
            if (permit != null) {
                permit.release();
            } else if (customPool != null) {
                customPool.finish(request);
            }
        }
    }

    /**
     * 从请求当前配置的请求池获取执行槽位并绑定原池实例；仅当精确类型为 {@link FixedRequestPool} 时使用凭证路径，避免绕过子类覆写
     */
    public static PoolSlot acquireSlot(final ForestRequest request) {
        final ForestRequestPool pool = request.pool();
        if (pool.getClass() == FixedRequestPool.class) {
            final Permit permit = ((FixedRequestPool) pool).acquire(request);
            return new PoolSlot(permit);
        }
        pool.awaitRequest(request);
        return new PoolSlot(pool, request);
    }

    public FixedRequestPool(ForestConfiguration configuration) {
        maxPoolSize = configuration.getMaxConnections();
        if (maxPoolSize == null) {
            maxPoolSize = DEFAULT_POOL_SIZE;
        }
        maxPoolSizePerRoute = configuration.getMaxRouteConnections();
        if (maxPoolSizePerRoute == null) {
            maxPoolSizePerRoute = DEFAULT_POOL_SIZE_PER_ROUTE;
        }
        maxQueueSize = configuration.getMaxRequestQueueSize();
        if (maxQueueSize == null) {
            maxQueueSize = DEFAULT_QUEUE_SIZE;
        }
    }

    /**
     * 申请一个执行级占槽凭证
     *
     * @param request Forest 请求对象
     * @return 强绑定当前池与占槽路由的 {@link Permit}
     */
    public Permit acquire(final ForestRequest request) {
        final ForestRoute route = request.route();
        final String routeKey = ForestRoute.domain(route.getHost(), route.getPort());
        lock.lock();
        try {
            if (!canEnterLocked(routeKey)) {
                final int currentRouteCount = routeCounts.getOrDefault(routeKey, 0);
                if (maxQueueSize <= 0 || waitingCount >= maxQueueSize) {
                    throw new ForestAbortException(request, this, currentRouteCount);
                }
                waitingCount++;
                try {
                    while (!canEnterLocked(routeKey)) {
                        available.await();
                    }
                } catch (InterruptedException e) {
                    // 恢复线程中断标志并在 finally 归还等待名额，绝不泄漏队列容量
                    Thread.currentThread().interrupt();
                    throw new ForestRuntimeException(e);
                } finally {
                    waitingCount--;
                }
            }
            runningCount++;
            runningPoolSize.set(runningCount);
            routeCounts.put(routeKey, routeCounts.getOrDefault(routeKey, 0) + 1);
            route.getRequestCount().incrementAndGet();
            return new Permit(this, routeKey, route);
        } finally {
            lock.unlock();
        }
    }

    /**
     * 归还执行级占槽凭证（校验 owner 与幂等释放，跨池误传不修改凭证及任一池计数）
     */
    public void release(final Permit permit) {
        if (permit == null || permit.owner != this) {
            return;
        }
        lock.lock();
        try {
            if (permit.released) {
                return;
            }
            permit.released = true;
            runningCount--;
            runningPoolSize.set(runningCount);
            final int nextRouteCount = routeCounts.getOrDefault(permit.routeKey, 0) - 1;
            if (nextRouteCount <= 0) {
                routeCounts.remove(permit.routeKey);
            } else {
                routeCounts.put(permit.routeKey, nextRouteCount);
            }
            permit.route.getRequestCount().decrementAndGet();
            available.signalAll();
        } finally {
            lock.unlock();
        }
    }

    private boolean canEnterLocked(final String routeKey) {
        return runningCount < maxPoolSize && routeCounts.getOrDefault(routeKey, 0) < maxPoolSizePerRoute;
    }

    /**
     * 提交请求（兼容旧版公开接口）
     *
     * @param request Forest请求对象
     */
    @Override
    public void awaitRequest(final ForestRequest request) {
        final Permit permit = acquire(request);
        lock.lock();
        try {
            Deque<Permit> deque = legacyPermits.get(request);
            if (deque == null) {
                deque = new ArrayDeque<>(2);
                legacyPermits.put(request, deque);
            }
            deque.push(permit);
        } finally {
            lock.unlock();
        }
    }

    /**
     * 请求完成（兼容旧版公开接口：仅归还已登记的有效占槽，对未占槽或重复调用幂等忽略）
     *
     * @param request Forest请求对象
     */
    @Override
    public void finish(final ForestRequest request) {
        if (request == null) {
            return;
        }
        final Permit permit;
        lock.lock();
        try {
            final Deque<Permit> deque = legacyPermits.get(request);
            if (deque == null || deque.isEmpty()) {
                return;
            }
            permit = deque.pop();
            if (deque.isEmpty()) {
                legacyPermits.remove(request);
            }
        } finally {
            lock.unlock();
        }
        release(permit);
    }

    /**
     * 获取当前池内指定路由（host:port）的活动请求数（供诊断与测试校验）
     */
    public int getRouteRunningSize(final String host, final int port) {
        final String routeKey = ForestRoute.domain(host, port);
        lock.lock();
        try {
            return routeCounts.getOrDefault(routeKey, 0);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Integer getRunningPoolSize() {
        return runningPoolSize.get();
    }

    @Override
    public Integer getMaxPoolSize() {
        return maxPoolSize;
    }

    @Override
    public Integer getMaxPoolSizePerRoute() {
        return maxPoolSizePerRoute;
    }

    @Override
    public Integer getMaxQueueSize() {
        return maxQueueSize;
    }

    @Override
    public Integer getQueueSize() {
        lock.lock();
        try {
            return waitingCount;
        } finally {
            lock.unlock();
        }
    }
}
