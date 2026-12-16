package com.dtflys.forest.test;

import com.dtflys.forest.annotation.Get;
import com.dtflys.forest.annotation.MethodLifeCycle;
import com.dtflys.forest.annotation.Post;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.converter.ForestEncoder;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.http.ForestSSE;
import com.dtflys.forest.interceptor.Interceptor;
import com.dtflys.forest.interceptor.InterceptorChain;
import com.dtflys.forest.interceptor.ResponseResult;
import com.dtflys.forest.interceptor.SSEInterceptor;
import com.dtflys.forest.lifecycles.MethodAnnotationLifeCycle;
import com.dtflys.forest.reflection.ForestMethod;
import com.dtflys.forest.sse.EventSource;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.Rule;
import org.junit.Test;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #36 离线回归测试：
 * 1. Interceptor#getOrder() 默认返回 0，按升序 + 同值 FIFO 稳定排序；
 * 2. 全局/接口级/方法级拦截器及自定义 @MethodLifeCycle 注解混排并全链路按序回调；
 * 3. 回调期动态 addInterceptor、外部修改 getInterceptors()（set/iterator.remove/subList.clear）不引发 CME 且刷新快照；
 * 4. ForestSSE 通过快照安全执行有序 SSEInterceptor。
 */
public class TestIssue36InterceptorOrderFixes {

    @Rule
    public MockWebServer server = new MockWebServer();

    private static final ThreadLocal<List<String>> TRACE = ThreadLocal.withInitial(ArrayList::new);

    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE, ElementType.METHOD})
    @MethodLifeCycle(SignLifeCycle.class)
    public @interface SignOrder {
    }

    public static class SignLifeCycle implements MethodAnnotationLifeCycle<SignOrder, Object> {
        @Override
        public void onMethodInitialized(ForestMethod method, SignOrder annotation) {
        }

        @Override
        public int getOrder() {
            return -10;
        }

        @Override
        public boolean beforeExecute(ForestRequest request) {
            TRACE.get().add("sign(-10):before");
            return true;
        }

        @Override
        public void onSuccess(Object data, ForestRequest request, ForestResponse response) {
            TRACE.get().add("sign(-10):success");
        }

        @Override
        public void afterExecute(ForestRequest request, ForestResponse response) {
            TRACE.get().add("sign(-10):after");
        }
    }

    public static class GlobalDefaultZeroInterceptor implements Interceptor<Object> {
        @Override
        public boolean beforeExecute(ForestRequest request) {
            TRACE.get().add("global(0):before");
            return true;
        }

        @Override
        public byte[] onBodyEncode(ForestRequest request, ForestEncoder encoder, byte[] encodedData) {
            TRACE.get().add("global(0):encode");
            return encodedData;
        }

        @Override
        public ResponseResult onResponse(ForestRequest request, ForestResponse response) {
            TRACE.get().add("global(0):response");
            return proceed();
        }

        @Override
        public void onSuccess(Object data, ForestRequest request, ForestResponse response) {
            TRACE.get().add("global(0):success");
        }

        @Override
        public void afterExecute(ForestRequest request, ForestResponse response) {
            TRACE.get().add("global(0):after");
        }
    }

    public static class BasePositiveInterceptor implements Interceptor<Object> {
        @Override
        public int getOrder() {
            return 20;
        }

        @Override
        public boolean beforeExecute(ForestRequest request) {
            TRACE.get().add("base(20):before");
            return true;
        }

        @Override
        public void onSuccess(Object data, ForestRequest request, ForestResponse response) {
            TRACE.get().add("base(20):success");
        }

        @Override
        public void afterExecute(ForestRequest request, ForestResponse response) {
            TRACE.get().add("base(20):after");
        }
    }

    public static class MethodNegativeInterceptor implements Interceptor<Object> {
        @Override
        public int getOrder() {
            return -100;
        }

        @Override
        public boolean beforeExecute(ForestRequest request) {
            TRACE.get().add("method(-100):before");
            return true;
        }

        @Override
        public byte[] onBodyEncode(ForestRequest request, ForestEncoder encoder, byte[] encodedData) {
            TRACE.get().add("method(-100):encode");
            return encodedData;
        }

        @Override
        public ResponseResult onResponse(ForestRequest request, ForestResponse response) {
            TRACE.get().add("method(-100):response");
            return proceed();
        }

        @Override
        public void onSuccess(Object data, ForestRequest request, ForestResponse response) {
            TRACE.get().add("method(-100):success");
        }

        @Override
        public void afterExecute(ForestRequest request, ForestResponse response) {
            TRACE.get().add("method(-100):after");
        }
    }

    public static class MethodZeroInterceptor implements Interceptor<Object> {
        @Override
        public boolean beforeExecute(ForestRequest request) {
            TRACE.get().add("method(0):before");
            return true;
        }

        @Override
        public void onSuccess(Object data, ForestRequest request, ForestResponse response) {
            TRACE.get().add("method(0):success");
        }

        @Override
        public void afterExecute(ForestRequest request, ForestResponse response) {
            TRACE.get().add("method(0):after");
        }
    }

    public static class EarlySSEInterceptor implements SSEInterceptor {
        @Override
        public int getOrder() {
            return -5;
        }

        @Override
        public void onSSEOpen(EventSource eventSource) {
            TRACE.get().add("sse(-5):open");
        }

        @Override
        public void onSSEClose(EventSource eventSource) {
            TRACE.get().add("sse(-5):close");
        }
    }

    public static class LateSSEInterceptor implements SSEInterceptor {
        @Override
        public int getOrder() {
            return 5;
        }

        @Override
        public void onSSEOpen(EventSource eventSource) {
            TRACE.get().add("sse(5):open");
        }

        @Override
        public void onSSEClose(EventSource eventSource) {
            TRACE.get().add("sse(5):close");
        }
    }

    @com.dtflys.forest.annotation.BaseRequest(interceptor = BasePositiveInterceptor.class)
    public interface OrderedClient {
        @Post(url = "http://127.0.0.1:${0}/ordered", interceptor = {MethodZeroInterceptor.class, MethodNegativeInterceptor.class})
        @SignOrder
        String callOrdered(int port, @com.dtflys.forest.annotation.Body String body);
    }

    public interface OrderedSseClient {
        @Get(url = "http://127.0.0.1:${0}/sse", interceptor = {LateSSEInterceptor.class, EarlySSEInterceptor.class})
        ForestSSE streamOrdered(int port);
    }

    @Test
    public void testGlobalBaseMethodAndLifeCycleOrderWithStability() {
        TRACE.get().clear();
        try {
            final ForestConfiguration config = ForestConfiguration.createConfiguration();
            config.setInterceptors(Collections.singletonList(GlobalDefaultZeroInterceptor.class));
            final OrderedClient client = config.createInstance(OrderedClient.class);

            server.enqueue(new MockResponse().setBody("ok"));
            final String result = client.callOrdered(server.getPort(), "hello");
            assertThat(result).isEqualTo("ok");

            // 期望顺序：method(-100) -> sign(-10) -> global(0) -> method(0) [同为0保持global先于method] -> base(20)
            assertThat(TRACE.get()).containsExactly(
                    "method(-100):before",
                    "sign(-10):before",
                    "global(0):before",
                    "method(0):before",
                    "base(20):before",
                    "method(-100):encode",
                    "global(0):encode",
                    "method(-100):response",
                    "global(0):response",
                    "method(-100):success",
                    "sign(-10):success",
                    "global(0):success",
                    "method(0):success",
                    "base(20):success",
                    "method(-100):after",
                    "sign(-10):after",
                    "global(0):after",
                    "method(0):after",
                    "base(20):after"
            );
        } finally {
            TRACE.remove();
        }
    }

    @Test
    public void testInterceptorChainExtremeOrdersSnapshotAndExternalMutations() {
        final InterceptorChain chain = new InterceptorChain();
        final List<String> seq = new ArrayList<>();

        final Interceptor minOrder = new Interceptor() {
            @Override
            public int getOrder() {
                return Integer.MIN_VALUE;
            }

            @Override
            public boolean beforeExecute(ForestRequest request) {
                seq.add("min");
                // 回调期间动态追加拦截器，不得抛出 ConcurrentModificationException
                chain.addInterceptor(new Interceptor() {
                    @Override
                    public int getOrder() {
                        return 100;
                    }

                    @Override
                    public boolean beforeExecute(ForestRequest req) {
                        seq.add("dynamic-100");
                        return true;
                    }
                });
                return true;
            }
        };
        final Interceptor maxOrder = new Interceptor() {
            @Override
            public int getOrder() {
                return Integer.MAX_VALUE;
            }

            @Override
            public boolean beforeExecute(ForestRequest request) {
                seq.add("max");
                return true;
            }
        };
        final Interceptor zeroA = new Interceptor() {
            @Override
            public boolean beforeExecute(ForestRequest request) {
                seq.add("zeroA");
                return true;
            }
        };
        final Interceptor zeroB = new Interceptor() {
            @Override
            public boolean beforeExecute(ForestRequest request) {
                seq.add("zeroB");
                return true;
            }
        };

        chain.addInterceptor(maxOrder)
                .addInterceptor(zeroA)
                .addInterceptor(minOrder)
                .addInterceptor(zeroB)
                .addInterceptor(null);

        assertThat(chain.beforeExecute(null)).isTrue();
        // 第一遍快照不应因 min 中途 addInterceptor 抛异常；min, zeroA, zeroB, max
        assertThat(seq).containsExactly("min", "zeroA", "zeroB", "max");

        // 下一轮应包含 dynamic-100（排在 zeroB 后、max 前）
        seq.clear();
        assertThat(chain.beforeExecute(null)).isTrue();
        assertThat(seq).containsExactly("min", "zeroA", "zeroB", "dynamic-100", "max");

        // 外部通过 getInterceptors() 执行 set / iterator.remove / subList.clear 均应刷新快照
        final LinkedList<Interceptor> liveList = chain.getInterceptors();
        liveList.set(1, new Interceptor() {
            @Override
            public boolean beforeExecute(ForestRequest request) {
                seq.add("replaced-zeroA");
                return true;
            }
        });
        seq.clear();
        chain.beforeExecute(null);
        assertThat(seq).contains("replaced-zeroA").doesNotContain("zeroA");

        final Iterator<Interceptor> it = liveList.iterator();
        it.next(); // min
        it.next(); // replaced-zeroA
        it.remove();
        seq.clear();
        chain.beforeExecute(null);
        assertThat(seq).doesNotContain("replaced-zeroA");

        liveList.subList(1, 2).clear();
        assertThat(chain.getInterceptorSnapshot().length).isEqualTo(liveList.size());
    }

    @Test
    public void testForestSseExecutesOrderedInterceptorsViaSnapshot() {
        TRACE.get().clear();
        try {
            final ForestConfiguration config = ForestConfiguration.createConfiguration();
            final OrderedSseClient client = config.createInstance(OrderedSseClient.class);

            server.enqueue(new MockResponse()
                    .setHeader("Content-Type", "text/event-stream; charset=utf-8")
                    .setBody("data: ping\n\n"));

            final AtomicInteger onMessageCount = new AtomicInteger(0);
            client.streamOrdered(server.getPort())
                    .setOnMessage(event -> onMessageCount.incrementAndGet())
                    .listen();

            assertThat(onMessageCount.get()).isEqualTo(1);
            assertThat(TRACE.get()).containsExactly("sse(-5):open", "sse(5):open", "sse(-5):close", "sse(5):close");
        } finally {
            TRACE.remove();
        }
    }
}
