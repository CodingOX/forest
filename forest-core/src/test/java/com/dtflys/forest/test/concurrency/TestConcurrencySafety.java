package com.dtflys.forest.test.concurrency;

import com.dtflys.forest.annotation.Get;
import com.dtflys.forest.annotation.Header;
import com.dtflys.forest.annotation.Query;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.utils.ForestCache;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.Rule;
import org.junit.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 并发安全与隔离性测试套件。
 *
 * <p>验证核心有状态组件（{@link ForestCache}、{@link ForestConfiguration}、代理客户端并发请求）
 * 在多线程争抢下的容量边界、过期一致性与请求上下文零串态。</p>
 */
public class TestConcurrencySafety {

    @Rule
    public MockWebServer server = new MockWebServer();

    public interface EchoClient {
        @Get("http://localhost:${port}/echo")
        String echo(@Query("id") String id, @Header("X-Req-Id") String reqId);
    }

    @Test(timeout = 15000)
    public void testForestCacheConcurrentPutGetBoundedCapacity() throws Exception {
        final int maxSize = 64;
        final ForestCache<String, String> cache = new ForestCache<>(maxSize);
        final int threads = 16;
        final int opsPerThread = 400;
        final ExecutorService pool = Executors.newFixedThreadPool(threads);
        final CountDownLatch startGate = new CountDownLatch(1);
        final List<Future<Void>> futures = new ArrayList<>();

        try {
            for (int t = 0; t < threads; t++) {
                final int tid = t;
                futures.add(pool.submit(() -> {
                    startGate.await();
                    for (int i = 0; i < opsPerThread; i++) {
                        // 混合热 key 与超出容量上限的冷 key，制造高频 LRU 淘汰与并发读写争抢
                        String key = (i % 5 == 0) ? ("hot-" + (i % 8)) : ("k-" + tid + "-" + i);
                        String expected = "val-" + key;
                        String actual = cache.get(key, () -> expected);
                        assertThat(actual).isNotNull().isEqualTo(expected);
                        if (i % 7 == 0) {
                            cache.put(key, expected);
                        }
                        // 每次并发操作后，缓存规模必须严格受 maxSize 约束
                        assertThat(cache.size()).isLessThanOrEqualTo(maxSize);
                    }
                    return null;
                }));
            }

            startGate.countDown();
            for (Future<Void> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
            assertThat(cache.size()).isLessThanOrEqualTo(maxSize);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test(timeout = 15000)
    public void testForestCacheExpirationUnderConcurrency() throws Exception {
        final ForestCache<String, Integer> cache = new ForestCache<>(32, Duration.ofMillis(80));
        final AtomicInteger counter = new AtomicInteger(0);

        Integer first = cache.get("token", counter::incrementAndGet);
        assertThat(first).isEqualTo(1);

        // ForestCache 语义为 expireAfterAccess（访问续期）：TTL 内持续访问应保持命中
        Thread.sleep(40);
        assertThat(cache.get("token")).isEqualTo(1);
        Thread.sleep(40);
        assertThat(cache.get("token")).isEqualTo(1);

        // 停止访问并静默超过 80ms TTL 后，条目应自动过期失效
        Thread.sleep(130);
        assertThat(cache.get("token")).isNull();

        // 过期后多线程并发重建，所有线程必须拿到非空且一致的新值
        final int threads = 8;
        final ExecutorService pool = Executors.newFixedThreadPool(threads);
        final CountDownLatch startGate = new CountDownLatch(1);
        final List<Future<Integer>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    startGate.await();
                    return cache.get("token", counter::incrementAndGet);
                }));
            }
            startGate.countDown();
            List<Integer> results = new ArrayList<>();
            for (Future<Integer> f : futures) {
                Integer v = f.get(5, TimeUnit.SECONDS);
                assertThat(v).isNotNull().isGreaterThanOrEqualTo(2);
                results.add(v);
            }
            // 重建完成后读取应稳定命中缓存中的同一值
            Integer settled = cache.get("token");
            assertThat(settled).isNotNull();
            assertThat(results).contains(settled);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test(timeout = 15000)
    public void testConfigurationVariableIsolationAndConcurrentProxyCreation() throws Exception {
        final ForestConfiguration confA = ForestConfiguration.createConfiguration();
        final ForestConfiguration confB = ForestConfiguration.createConfiguration();
        confA.setVariableValue("env", "alpha");
        confB.setVariableValue("env", "beta");

        final int threads = 12;
        final ExecutorService pool = Executors.newFixedThreadPool(threads);
        final CountDownLatch startGate = new CountDownLatch(1);
        final List<Future<Void>> futures = new ArrayList<>();

        try {
            for (int t = 0; t < threads; t++) {
                final boolean useA = (t % 2 == 0);
                futures.add(pool.submit(() -> {
                    startGate.await();
                    ForestConfiguration conf = useA ? confA : confB;
                    String expectedEnv = useA ? "alpha" : "beta";
                    for (int i = 0; i < 50; i++) {
                        EchoClient client = conf.createInstance(EchoClient.class);
                        assertThat(client).isNotNull();
                        assertThat(conf.getVariableValue("env")).isEqualTo(expectedEnv);
                    }
                    return null;
                }));
            }
            startGate.countDown();
            for (Future<Void> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test(timeout = 15000)
    public void testConcurrentRequestsDoNotCrossContaminate() throws Exception {
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath();
                String reqId = request.getHeader("X-Req-Id");
                return new MockResponse()
                        .setResponseCode(200)
                        .setBody(path + "|" + reqId);
            }
        });

        final ForestConfiguration conf = ForestConfiguration.createConfiguration();
        conf.setVariableValue("port", server.getPort());
        conf.setMaxConnections(32);
        conf.setMaxRouteConnections(32);
        final EchoClient client = conf.createInstance(EchoClient.class);

        final int threads = 12;
        final int requestsPerThread = 10;
        final ExecutorService pool = Executors.newFixedThreadPool(threads);
        final CountDownLatch startGate = new CountDownLatch(1);
        final List<Future<Void>> futures = new ArrayList<>();

        try {
            for (int t = 0; t < threads; t++) {
                final int tid = t;
                futures.add(pool.submit((Callable<Void>) () -> {
                    startGate.await();
                    for (int i = 0; i < requestsPerThread; i++) {
                        String id = "u-" + tid + "-" + i;
                        String reqId = "req-" + tid + "-" + i;
                        String resp = client.echo(id, reqId);
                        assertThat(resp).isEqualTo("/echo?id=" + id + "|" + reqId);
                    }
                    return null;
                }));
            }
            startGate.countDown();
            for (Future<Void> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
            assertThat(server.getRequestCount()).isEqualTo(threads * requestsPerThread);
        } finally {
            pool.shutdownNow();
        }
    }
}
