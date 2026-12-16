package com.dtflys.forest.test;

import com.dtflys.forest.annotation.Body;
import com.dtflys.forest.annotation.BodyType;
import com.dtflys.forest.annotation.LogEnabled;
import com.dtflys.forest.annotation.LogHandler;
import com.dtflys.forest.annotation.Post;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.converter.form.DefaultFormConvertor;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.logging.DefaultLogHandler;
import com.dtflys.forest.logging.ForestLogHandler;
import com.dtflys.forest.logging.LogConfiguration;
import com.dtflys.forest.logging.RequestLogMessage;
import com.dtflys.forest.logging.ResponseLogMessage;
import com.dtflys.forest.reflection.DefaultObjectFactory;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.Rule;
import org.junit.Test;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #35 离线回归测试：
 * 1. 方法级/类级 @LogHandler 延迟通过 ForestObjectFactory 解析，容器未就绪时返回临时默认实例且不缓存污染；
 * 2. @LogEnabled 元数据态 LogConfiguration#getLogHandler() 保持返回 null，不遮蔽全局自定义 ForestLogHandler；
 * 3. DefaultFormConvertor 及其非 public (ForestConfiguration) 子类在 @BodyType(encoder=...) 正常实例化，且多配置实例缓存严格隔离。
 */
public class TestIssue35LogHandlerAndFormConvertorFixes {

    @Rule
    public MockWebServer server = new MockWebServer();

    public static class MethodInjectedLogHandler extends DefaultLogHandler {
        private final String tag;
        private final AtomicInteger requestLogs = new AtomicInteger(0);

        public MethodInjectedLogHandler(String tag) {
            this.tag = tag;
        }

        @Override
        public void logRequest(RequestLogMessage requestLogMessage) {
            requestLogs.incrementAndGet();
            super.logRequest(requestLogMessage);
        }

        public String getTag() {
            return tag;
        }
    }

    public static class BaseInjectedLogHandler extends DefaultLogHandler {
        private final AtomicInteger requestLogs = new AtomicInteger(0);

        @Override
        public void logRequest(RequestLogMessage requestLogMessage) {
            requestLogs.incrementAndGet();
            super.logRequest(requestLogMessage);
        }
    }

    static class CustomNonPublicFormConvertor extends DefaultFormConvertor {
        private final ForestConfiguration boundConfig;

        CustomNonPublicFormConvertor(ForestConfiguration configuration) {
            super(configuration);
            this.boundConfig = configuration;
        }

        public ForestConfiguration getBoundConfig() {
            return boundConfig;
        }

        @Override
        public String encodeToString(Object obj) {
            return super.encodeToString(obj) + "&custom=1";
        }
    }

    public static class FormPayload {
        private String name;

        public FormPayload(String name) {
            this.name = name;
        }

        public String getName() {
            return name;
        }
    }

    public interface MethodLogHandlerClient {
        @Post("http://127.0.0.1:${0}/log-method")
        @LogEnabled(value = true, logResponseStatus = false)
        @LogHandler(MethodInjectedLogHandler.class)
        String callMethodHandler(int port);

        @Post("http://127.0.0.1:${0}/log-enabled-only")
        @LogEnabled(value = true)
        String callGlobalWithLogEnabled(int port);

        @Post("http://127.0.0.1:${0}/form-sub")
        @BodyType(type = "form", encoder = CustomNonPublicFormConvertor.class)
        String postWithSubFormConvertor(int port, @Body FormPayload payload);

        @Post("http://127.0.0.1:${0}/form-default")
        @BodyType(type = "form", encoder = DefaultFormConvertor.class)
        String postWithDefaultFormConvertor(int port, @Body FormPayload payload);
    }

    @LogHandler(BaseInjectedLogHandler.class)
    public interface BaseLogHandlerClient {
        @Post("http://127.0.0.1:${0}/log-base")
        String callBaseHandler(int port);
    }

    @Test
    public void testLogHandlerDeferredResolutionAndNotCachedWhenNotReady() {
        final AtomicBoolean ready = new AtomicBoolean(false);
        final MethodInjectedLogHandler diHandler = new MethodInjectedLogHandler("di-injected");
        final DefaultObjectFactory objectFactory = new DefaultObjectFactory() {
            @Override
            public boolean isReady() {
                return ready.get();
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T> T getObject(Class<T> clazz, ForestConfiguration configuration) {
                if (clazz == MethodInjectedLogHandler.class) {
                    return (T) diHandler;
                }
                return super.getObject(clazz, configuration);
            }
        };

        final ForestConfiguration config = ForestConfiguration.createConfiguration();
        config.setForestObjectFactory(objectFactory);
        final MethodLogHandlerClient client = config.createInstance(MethodLogHandlerClient.class);

        // 容器未就绪时：先发出一次请求，只使用临时 DefaultLogHandler，绝不缓存覆盖后续解析
        server.enqueue(new MockResponse().setBody("ok-1"));
        final String res1 = client.callMethodHandler(server.getPort());
        assertThat(res1).isEqualTo("ok-1");
        assertThat(diHandler.requestLogs.get()).isEqualTo(0);

        // 容器就绪后再次请求：应延迟从对象工厂解析出 diHandler 并使用
        ready.set(true);
        server.enqueue(new MockResponse().setBody("ok-2"));
        final String res2 = client.callMethodHandler(server.getPort());
        assertThat(res2).isEqualTo("ok-2");
        assertThat(diHandler.requestLogs.get()).isEqualTo(1);
    }

    @Test
    public void testLogEnabledMetadataDoesNotMaskGlobalLogHandlerAndRespectsExplicitSetter() {
        final LogConfiguration metadata = new LogConfiguration();
        assertThat(metadata.getLogHandler()).isNull();
        assertThat(metadata.getLogHandlerDirect()).isNull();

        final ForestConfiguration config = ForestConfiguration.createConfiguration();
        final AtomicInteger customCalls = new AtomicInteger(0);
        final AtomicReference<ForestLogHandler> lateGlobalHandler = new AtomicReference<>();

        // 模拟在创建接口代理之后才由容器/用户延迟绑定全局 logHandler
        config.setLogHandlerInitializer(() -> {
            final ForestLogHandler handler = new DefaultLogHandler() {
                @Override
                public void logRequest(RequestLogMessage requestLogMessage) {
                    customCalls.incrementAndGet();
                    super.logRequest(requestLogMessage);
                }

                @Override
                public void logResponseStatus(ResponseLogMessage responseLogMessage) {
                    super.logResponseStatus(responseLogMessage);
                }
            };
            lateGlobalHandler.set(handler);
            config.applyResolvedLogHandler(handler);
        });

        final MethodLogHandlerClient client = config.createInstance(MethodLogHandlerClient.class);
        server.enqueue(new MockResponse().setBody("ok-enabled"));
        assertThat(client.callGlobalWithLogEnabled(server.getPort())).isEqualTo("ok-enabled");
        assertThat(customCalls.get()).isEqualTo(1);
        assertThat(config.getLogHandler()).isSameAs(lateGlobalHandler.get());

        // 显式调用 setLogHandler 后，applyResolvedLogHandler 不得再覆盖
        final DefaultLogHandler manual = new DefaultLogHandler();
        config.setLogHandlerInitializer(() -> {});
        config.setLogHandler(manual);
        assertThat(config.applyResolvedLogHandler(new DefaultLogHandler())).isFalse();
        assertThat(config.getLogHandler()).isSameAs(manual);
    }

    @Test
    public void testBaseLogHandlerUsesObjectFactoryAfterReady() {
        final BaseInjectedLogHandler baseHandler = new BaseInjectedLogHandler();
        final ForestConfiguration config = ForestConfiguration.createConfiguration();
        config.getForestObjectFactory().registerObject(BaseInjectedLogHandler.class, baseHandler);

        final BaseLogHandlerClient client = config.createInstance(BaseLogHandlerClient.class);
        server.enqueue(new MockResponse().setBody("base-ok"));
        assertThat(client.callBaseHandler(server.getPort())).isEqualTo("base-ok");
        assertThat(baseHandler.requestLogs.get()).isEqualTo(1);
    }

    @Test
    public void testDefaultFormConvertorSubclassAndConfigBoundCacheIsolation() throws Exception {
        final DefaultObjectFactory sharedFactory = new DefaultObjectFactory();
        final ForestConfiguration cfgA = ForestConfiguration.createConfiguration();
        final ForestConfiguration cfgB = ForestConfiguration.createConfiguration();
        cfgA.setForestObjectFactory(sharedFactory);
        cfgB.setForestObjectFactory(sharedFactory);

        final CustomNonPublicFormConvertor convA1 = sharedFactory.getObject(CustomNonPublicFormConvertor.class, cfgA);
        final CustomNonPublicFormConvertor convA2 = sharedFactory.getObject(CustomNonPublicFormConvertor.class, cfgA);
        final CustomNonPublicFormConvertor convB = sharedFactory.getObject(CustomNonPublicFormConvertor.class, cfgB);

        assertThat(convA1).isSameAs(convA2);
        assertThat(convA1).isNotSameAs(convB);
        assertThat(convA1.getBoundConfig()).isSameAs(cfgA);
        assertThat(convB.getBoundConfig()).isSameAs(cfgB);

        final MethodLogHandlerClient client = cfgA.createInstance(MethodLogHandlerClient.class);
        server.enqueue(new MockResponse().setBody("sub-ok"));
        assertThat(client.postWithSubFormConvertor(server.getPort(), new FormPayload("forest"))).isEqualTo("sub-ok");
        final RecordedRequest req1 = server.takeRequest(2, TimeUnit.SECONDS);
        assertThat(req1.getBody().readUtf8()).contains("name=forest");

        server.enqueue(new MockResponse().setBody("def-ok"));
        assertThat(client.postWithDefaultFormConvertor(server.getPort(), new FormPayload("core"))).isEqualTo("def-ok");
        final RecordedRequest req2 = server.takeRequest(2, TimeUnit.SECONDS);
        assertThat(req2.getBody().readUtf8()).contains("name=core");

        // non-singleton 获取 (ForestConfiguration) 子类同样应成功并隔离
        final ForestRequest<?> dummy = cfgA.get("http://127.0.0.1/test");
        assertThat(dummy).isNotNull();
        assertThat(cfgA.getForestObject(CustomNonPublicFormConvertor.class, false)).isNotSameAs(convA1);
    }
}
