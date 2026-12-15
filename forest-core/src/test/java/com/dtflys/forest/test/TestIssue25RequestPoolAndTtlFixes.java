package com.dtflys.forest.test;

import com.dtflys.forest.callback.OnRetry;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.exceptions.ForestAbortException;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.http.ForestRoute;
import com.dtflys.forest.http.ForestRoutes;
import com.dtflys.forest.interceptor.Interceptor;
import com.dtflys.forest.pool.FixedRequestPool;
import com.dtflys.forest.utils.ForestCache;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #25 离线回归测试：
 * 覆盖跨池共享路由无永久等待（P0-01）、ForestRoutes LRU 淘汰不绕过限额（P1-13）、高并发不负值、
 * 排队中断不泄漏且不重试、单槽位 HTTP 500/IOException 重试及 onRetry 改头、单槽位 302 多跳/下载重定向不死锁、
 * Permit 跨池校验、FixedRequestPool 子类扩展兼容、拦截器中途换池归还原池以及缓存整秒/小数秒 TTL。
 */
public class TestIssue25RequestPoolAndTtlFixes {

    @Rule
    public MockWebServer server = new MockWebServer();

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    /**
     * P0-01: 两个独立 FixedRequestPool 共享同一路由且 maxRouteConnections = 1：
     * poolA 占槽释放后，不在 poolB 制造任何额外释放事件，poolB 必须可独立顺利占槽并完成
     */
    @Test(timeout = 10000)
    public void testTwoPoolsSharingSameRouteDoNotDeadlock() throws Exception {
        ForestConfiguration confA = ForestConfiguration.createConfiguration()
                .setMaxConnections(2).setMaxRouteConnections(1).setMaxRequestQueueSize(2);
        ForestConfiguration confB = ForestConfiguration.createConfiguration()
                .setMaxConnections(2).setMaxRouteConnections(1).setMaxRequestQueueSize(2);
        FixedRequestPool poolA = (FixedRequestPool) confA.getPool();
        FixedRequestPool poolB = (FixedRequestPool) confB.getPool();

        ForestRequest<?> reqA = confA.get("http://shared-pool-host.local:8080/a");
        ForestRequest<?> reqB = confB.get("http://shared-pool-host.local:8080/b");

        FixedRequestPool.Permit permitA = poolA.acquire(reqA);
        assertThat(poolA.getRouteRunningSize("shared-pool-host.local", 8080)).isEqualTo(1);

        // poolB 使用池级独立路由计数：直接准入且不会陷入等待 poolA 通知的死锁
        ExecutorService exec = Executors.newSingleThreadExecutor();
        try {
            Future<FixedRequestPool.Permit> fB = exec.submit(() -> poolB.acquire(reqB));
            FixedRequestPool.Permit permitB = fB.get(3, TimeUnit.SECONDS);
            assertThat(poolB.getRouteRunningSize("shared-pool-host.local", 8080)).isEqualTo(1);
            permitA.release();
            permitB.release();
        } finally {
            exec.shutdownNow();
        }
        assertThat(poolA.getRunningPoolSize()).isEqualTo(0);
        assertThat(poolB.getRunningPoolSize()).isEqualTo(0);
        assertThat(poolA.getRouteRunningSize("shared-pool-host.local", 8080)).isEqualTo(0);
        assertThat(poolB.getRouteRunningSize("shared-pool-host.local", 8080)).isEqualTo(0);
    }

    /**
     * P1-13: 超过 512 个不同域名触发全局 ForestRoutes LRU 淘汰后，池内对目标域名的并发限额依然严格生效
     */
    @Test(timeout = 10000)
    public void testPoolPerRouteLimitSurvivesGlobalRouteCacheEviction() {
        ForestConfiguration conf = ForestConfiguration.createConfiguration()
                .setMaxConnections(10).setMaxRouteConnections(1).setMaxRequestQueueSize(0);
        FixedRequestPool pool = (FixedRequestPool) conf.getPool();
        ForestRequest<?> req1 = conf.get("http://lru-victim.local:9090/1");
        FixedRequestPool.Permit permit1 = pool.acquire(req1);

        // 访问 600 个不同域名淘汰 ForestRoutes(512) 缓存中的 lru-victim.local:9090
        for (int i = 0; i < 600; i++) {
            ForestRoutes.getRoute("evictor-" + i + ".local", 80);
        }
        ForestRequest<?> req2 = conf.get("http://lru-victim.local:9090/2");
        assertThatThrownBy(() -> pool.acquire(req2))
                .isInstanceOf(ForestAbortException.class)
                .hasMessageContaining("route requests = 1");

        permit1.release();
        assertThat(pool.getRunningPoolSize()).isEqualTo(0);
        assertThat(pool.getRouteRunningSize("lru-victim.local", 9090)).isEqualTo(0);
    }

    /**
     * #I8AQ66 + R2-P1-03: 高并发超载拒绝下 runningPoolSize / routeCount 严禁变负或超上限；
     * Permit 跨池误归还不污染任一池；重复 finish 幂等忽略；自定义 FixedRequestPool 子类覆写不被绕过
     */
    @Test(timeout = 15000)
    public void testHighConcurrencyNonNegativePermitOwnershipAndSubclassCompat() throws Exception {
        ForestConfiguration conf = ForestConfiguration.createConfiguration()
                .setMaxConnections(3).setMaxRouteConnections(2).setMaxRequestQueueSize(2);
        FixedRequestPool pool = (FixedRequestPool) conf.getPool();

        int threads = 24;
        ExecutorService exec = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger maxObservedRunning = new AtomicInteger(0);
        AtomicInteger maxObservedRoute = new AtomicInteger(0);
        AtomicInteger acquiredCount = new AtomicInteger(0);
        AtomicInteger rejectedCount = new AtomicInteger(0);
        AtomicBoolean negativeObserved = new AtomicBoolean(false);
        try {
            for (int i = 0; i < threads; i++) {
                exec.submit(() -> {
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        ForestRequest<?> r = conf.get("http://stress-host.local:8080/x");
                        FixedRequestPool.Permit p = pool.acquire(r);
                        acquiredCount.incrementAndGet();
                        try {
                            int curRun = pool.getRunningPoolSize();
                            int curRoute = pool.getRouteRunningSize("stress-host.local", 8080);
                            if (curRun < 0 || curRoute < 0) {
                                negativeObserved.set(true);
                            }
                            maxObservedRunning.accumulateAndGet(curRun, Math::max);
                            maxObservedRoute.accumulateAndGet(curRoute, Math::max);
                            Thread.sleep(15);
                        } finally {
                            p.release();
                            // 重复 release 必须幂等
                            p.release();
                        }
                    } catch (ForestAbortException e) {
                        rejectedCount.incrementAndGet();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            assertThat(done.await(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            exec.shutdownNow();
        }

        assertThat(negativeObserved.get()).isFalse();
        assertThat(maxObservedRunning.get()).isLessThanOrEqualTo(3);
        assertThat(maxObservedRoute.get()).isLessThanOrEqualTo(2);
        assertThat(acquiredCount.get()).isGreaterThan(0);
        assertThat(rejectedCount.get()).isGreaterThan(0);
        assertThat(pool.getRunningPoolSize()).isEqualTo(0);
        assertThat(pool.getQueueSize()).isEqualTo(0);
        assertThat(pool.getRouteRunningSize("stress-host.local", 8080)).isEqualTo(0);

        // 旧 API 对未占槽请求误调用 finish 不应把计数减为负
        ForestRequest<?> neverAcquired = conf.get("http://stress-host.local:8080/never");
        pool.finish(neverAcquired);
        assertThat(pool.getRunningPoolSize()).isEqualTo(0);
        assertThat(neverAcquired.route().getRequestCount().get()).isGreaterThanOrEqualTo(0);

        // Permit 所属池强校验：poolB.release(permitFromPoolA) 不修改 permit 也不污染任一池
        ForestConfiguration confB = ForestConfiguration.createConfiguration().setMaxConnections(2).setMaxRouteConnections(2);
        FixedRequestPool poolB = (FixedRequestPool) confB.getPool();
        FixedRequestPool.Permit permitA = pool.acquire(conf.get("http://owner-check.local:80/1"));
        poolB.release(permitA);
        assertThat(pool.getRunningPoolSize()).isEqualTo(1);
        assertThat(poolB.getRunningPoolSize()).isEqualTo(0);
        pool.release(permitA);
        assertThat(pool.getRunningPoolSize()).isEqualTo(0);

        // 自定义 FixedRequestPool 子类覆写 awaitRequest/finish 不被绕过
        AtomicInteger subAwaitCalls = new AtomicInteger(0);
        AtomicInteger subFinishCalls = new AtomicInteger(0);
        ForestConfiguration subConf = ForestConfiguration.createConfiguration();
        FixedRequestPool subPool = new FixedRequestPool(subConf) {
            @Override
            public void awaitRequest(ForestRequest request) {
                subAwaitCalls.incrementAndGet();
                super.awaitRequest(request);
            }

            @Override
            public void finish(ForestRequest request) {
                subFinishCalls.incrementAndGet();
                super.finish(request);
            }
        };
        subConf.setPool(subPool);
        server.enqueue(new MockResponse().setBody("sub-ok"));
        assertThat(subConf.get("http://localhost:" + server.getPort() + "/sub").executeAsString()).isEqualTo("sub-ok");
        assertThat(subAwaitCalls.get()).isEqualTo(1);
        assertThat(subFinishCalls.get()).isEqualTo(1);
    }

    /**
     * P1-15: 排队线程被中断时必须清理队列槽位、恢复中断标志、且开启自动重试时不重新进入重试循环
     */
    @Test(timeout = 15000)
    public void testInterruptedWaitingThreadDoesNotLeakQueueOrRetry() throws Exception {
        for (String backend : new String[]{"httpclient", "okhttp3"}) {
            ForestConfiguration conf = ForestConfiguration.createConfiguration()
                    .setBackendName(backend)
                    .setMaxConnections(1)
                    .setMaxRouteConnections(1)
                    .setMaxRequestQueueSize(1);
            FixedRequestPool pool = (FixedRequestPool) conf.getPool();
            ForestRequest<?> blockerReq = conf.get("http://localhost:" + server.getPort() + "/block");
            FixedRequestPool.Permit blockerPermit = pool.acquire(blockerReq);

            AtomicInteger retryCallbacks = new AtomicInteger(0);
            AtomicBoolean interruptedFlagPreserved = new AtomicBoolean(false);
            AtomicReference<Throwable> caught = new AtomicReference<>();
            CountDownLatch started = new CountDownLatch(1);
            Thread waiter = new Thread(() -> {
                started.countDown();
                try {
                    conf.get("http://localhost:" + server.getPort() + "/wait-" + backend)
                            .maxRetryCount(3)
                            .onRetry((req, res) -> retryCallbacks.incrementAndGet())
                            .executeAsString();
                } catch (Throwable th) {
                    caught.set(th);
                    interruptedFlagPreserved.set(Thread.currentThread().isInterrupted());
                }
            });
            try {
                waiter.start();
                assertThat(started.await(3, TimeUnit.SECONDS)).isTrue();
                long deadline = System.currentTimeMillis() + 3000;
                while (pool.getQueueSize() < 1 && System.currentTimeMillis() < deadline) {
                    Thread.sleep(10);
                }
                assertThat(pool.getQueueSize()).isEqualTo(1);
                waiter.interrupt();
                waiter.join(5000);
                assertThat(waiter.isAlive()).isFalse();
            } finally {
                blockerPermit.release();
            }

            assertThat(caught.get()).isInstanceOf(ForestRuntimeException.class)
                    .hasCauseInstanceOf(InterruptedException.class);
            assertThat(interruptedFlagPreserved.get()).as("backend=" + backend).isTrue();
            assertThat(retryCallbacks.get()).as("must not retry on pool interrupt backend=" + backend).isEqualTo(0);
            assertThat(pool.getQueueSize()).isEqualTo(0);
            assertThat(pool.getRunningPoolSize()).isEqualTo(0);
        }
    }

    /**
     * P1-16 + R2-P0-01: 双后端在 maxPoolSize = 1 下执行：
     * 1) HTTP 500 -> 200 重试（含 onRetry 动态改请求头，断言第二轮服务端收到新 Header 且响应不是首轮缓存）
     * 2) 首次网络 IOException（DISCONNECT_AT_START 进入 executor catch）-> 200 重试（覆盖 OkHttp3 原死锁点）
     * 3) 拦截器运行中途切换 configuration.setPool(poolB) 不污染任一池
     */
    @Test(timeout = 20000)
    public void testSingleSlotRetriesAndOnRetryMutationAndMidFlightPoolSwitch() throws Exception {
        for (String backend : new String[]{"httpclient", "okhttp3"}) {
            ForestConfiguration conf = ForestConfiguration.createConfiguration()
                    .setBackendName(backend)
                    .setMaxConnections(1)
                    .setMaxRouteConnections(1)
                    .setMaxRequestQueueSize(1);

            // 1) HTTP 500 -> 200 + onRetry 修改请求头
            server.enqueue(new MockResponse().setResponseCode(500).setBody("first-500"));
            server.enqueue(new MockResponse().setResponseCode(200).setBody("second-200"));
            List<ForestResponse<?>> seenInRetry = new ArrayList<>();
            ForestResponse<String> resp = conf.get("http://localhost:" + server.getPort() + "/retry-500-" + backend)
                    .addHeader("X-Attempt", "initial")
                    .maxRetryCount(2)
                    .maxRetryInterval(10)
                    .onRetry((req, res) -> {
                        seenInRetry.add(res);
                        req.getHeaders().setHeader("X-Attempt", "retried");
                    })
                    .execute(new com.dtflys.forest.utils.TypeReference<ForestResponse<String>>() {});

            assertThat(resp.getStatusCode()).as("backend=" + backend).isEqualTo(200);
            assertThat(resp.getResult()).isEqualTo("second-200");
            assertThat(seenInRetry).hasSize(1);
            assertThat(resp).isNotSameAs(seenInRetry.get(0));
            RecordedRequest r1 = server.takeRequest(5, TimeUnit.SECONDS);
            RecordedRequest r2 = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(r1.getHeader("X-Attempt")).isEqualTo("initial");
            assertThat(r2.getHeader("X-Attempt")).isEqualTo("retried");
            assertThat(conf.getPool().getRunningPoolSize()).isEqualTo(0);

            // 2) 首次网络 IOException（NO_RESPONSE + 短读超时确保进入 Forest 执行器 catch 块，不被底层客户端内部重试吞掉）-> 200 无死锁
            server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));
            server.enqueue(new MockResponse().setResponseCode(200).setBody("recovered-after-io-" + backend));
            AtomicInteger ioRetryCount = new AtomicInteger(0);
            String ioRecovered = conf.get("http://localhost:" + server.getPort() + "/retry-io-" + backend)
                    .readTimeout(150)
                    .maxRetryCount(2)
                    .maxRetryInterval(10)
                    .onRetry((req, res) -> ioRetryCount.incrementAndGet())
                    .executeAsString();
            assertThat(ioRecovered).as("backend=" + backend).isEqualTo("recovered-after-io-" + backend);
            assertThat(ioRetryCount.get()).as("Forest retry must trigger on IOException backend=" + backend).isEqualTo(1);
            assertThat(conf.getPool().getRunningPoolSize()).isEqualTo(0);
            // 清空已消费请求队列
            server.takeRequest(5, TimeUnit.SECONDS);
            server.takeRequest(5, TimeUnit.SECONDS);

            // 3) 拦截器运行中途切换 poolB：原 poolA 与新 poolB 均精准归 0
            ForestConfiguration switchConf = ForestConfiguration.createConfiguration()
                    .setBackendName(backend)
                    .setMaxConnections(2).setMaxRouteConnections(2);
            FixedRequestPool poolA = (FixedRequestPool) switchConf.getPool();
            FixedRequestPool poolB = new FixedRequestPool(ForestConfiguration.createConfiguration().setMaxConnections(2));
            server.enqueue(new MockResponse().setBody("switched-ok"));
            String switched = switchConf.get("http://localhost:" + server.getPort() + "/switch-" + backend)
                    .addInterceptor(new Interceptor<Object>() {
                        @Override
                        public void onSuccess(Object data, ForestRequest request, ForestResponse response) {
                            request.getConfiguration().setPool(poolB);
                        }
                    })
                    .executeAsString();
            assertThat(switched).isEqualTo("switched-ok");
            assertThat(poolA.getRunningPoolSize()).isEqualTo(0);
            assertThat(poolB.getRunningPoolSize()).isEqualTo(0);
            server.takeRequest(5, TimeUnit.SECONDS);
        }
    }

    /**
     * R2-P0-02: 单槽位（maxPoolSize = 1, maxQueueSize = 2）下自动重定向不发生持槽重入死锁：
     * 覆盖 302 -> 200、连续两跳 302 -> 302 -> 200 以及 @DownloadFile 重定向 302 -> 200
     */
    @Test(timeout = 20000)
    public void testSingleSlotAutoRedirectionDoesNotDeadlock() throws Exception {
        for (String backend : new String[]{"httpclient", "okhttp3"}) {
            ForestConfiguration conf = ForestConfiguration.createConfiguration()
                    .setBackendName(backend)
                    .setMaxConnections(1)
                    .setMaxRouteConnections(1)
                    .setMaxRequestQueueSize(2);

            // 1) 连续两跳 302 -> 302 -> 200
            server.enqueue(new MockResponse().setResponseCode(302).addHeader("Location", server.url("/hop2").toString()));
            server.enqueue(new MockResponse().setResponseCode(302).addHeader("Location", server.url("/final").toString()));
            server.enqueue(new MockResponse().setResponseCode(200).setBody("final-hop-" + backend));
            String body = conf.get("http://localhost:" + server.getPort() + "/hop1")
                    .autoRedirects(true)
                    .executeAsString();
            assertThat(body).isEqualTo("final-hop-" + backend);
            assertThat(conf.getPool().getRunningPoolSize()).isEqualTo(0);

            // 2) 下载请求遇到 302 重定向
            File dir = temporaryFolder.newFolder("redir-dl-" + backend);
            server.enqueue(new MockResponse().setResponseCode(302).addHeader("Location", server.url("/file-real").toString()));
            server.enqueue(new MockResponse().setResponseCode(200).setBody("redirected-file-bytes"));
            File downloaded = conf.get("http://localhost:" + server.getPort() + "/file-redir")
                    .autoRedirects(true)
                    .setDownloadFile(dir.getAbsolutePath(), "redir.txt")
                    .execute(File.class);
            assertThat(new String(Files.readAllBytes(downloaded.toPath()), StandardCharsets.UTF_8))
                    .isEqualTo("redirected-file-bytes");
            assertThat(conf.getPool().getRunningPoolSize()).isEqualTo(0);
        }
    }

    /**
     * P1-17: 验证 ForestConfiguration.getBackendClientCache() 对整秒（1s）与带小数秒（1.5s）Duration 的 TTL 生效：
     * 1) Duration.ofSeconds(1) 在旧版 getNano()==0 下永不过期，修复后 >1s 必须过期
     * 2) Duration.ofMillis(1500) 在旧版 getNano()==500ms 下会提前过期，修复后 700ms 仍命中、>1.5s 后过期
     */
    @Test(timeout = 10000)
    public void testBackendClientCacheExpireTimeHandlesWholeAndFractionalSeconds() throws Exception {
        // 1) 整秒 Duration.ofSeconds(1)
        ForestConfiguration wholeSecConf = ForestConfiguration.createConfiguration();
        wholeSecConf.setBackendClientCacheExpireTime(Duration.ofSeconds(1));
        ForestCache<String, Object> wholeCache = wholeSecConf.getBackendClientCache();
        wholeCache.put("k1", "v1");
        Thread.sleep(1150);
        assertThat(wholeCache.get("k1")).isNull();

        // 2) 带小数秒 Duration.ofMillis(1500)（等待期间不调用 get() 刷新访问时间）
        ForestConfiguration fracConf = ForestConfiguration.createConfiguration();
        fracConf.setBackendClientCacheExpireTime(Duration.ofMillis(1500));
        ForestCache<String, Object> fracCache = fracConf.getBackendClientCache();
        fracCache.put("k2", "v2");
        Thread.sleep(700);
        assertThat(fracCache.get("k2")).isEqualTo("v2");
        // 上次 get 刷新了最后访问时间，再等待 1650ms 验证到期淘汰
        Thread.sleep(1650);
        assertThat(fracCache.get("k2")).isNull();
    }
}
