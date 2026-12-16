package com.dtflys.forest.springboot3.test;

import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.converter.json.ForestFastjsonConverter;
import com.dtflys.forest.converter.json.ForestJacksonConverter;
import com.dtflys.forest.converter.json.ForestJsonConverter;
import com.dtflys.forest.spring.ConverterBeanListener;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import jakarta.annotation.PostConstruct;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.Rule;
import org.junit.Test;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.support.GenericApplicationContext;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #34（含 #32 Java 17 编译期 record）Spring Boot 3 离线集成测试：
 * 1. YAML 指定 ForestJacksonConverter + 容器存在自定义 ObjectMapper Bean：保留 Spring ObjectMapper 模块与特性并应用 dateFormat；
 * 2. YAML 指定 ForestJacksonConverter + 容器无 ObjectMapper Bean：回退 0 参构造，不造裸 ObjectMapper；
 * 3. @PostConstruct / InitializingBean（顺序早于 @Bean ForestConverter）与 SmartLifecycle（模拟 MQ 消费者）均命中自定义 @Bean Converter；
 * 4. @Bean ForestConverter 与 YAML 声明式配置同时存在时，严格保持 @Bean > YAML > 默认优先级；
 * 5. 双 ApplicationContext 隔离、跨上下文事件屏蔽与 ContextClosedEvent 回调解绑防泄漏；
 * 6. Java 17 真实编译期 record 经 ForestFastjsonConverter 与 ForestJacksonConverter 序列化完整输出。
 */
public class TestIssue34ConverterLifecycleAndObjectMapper extends BaseSpringBootTest {

    @Rule
    public MockWebServer server = new MockWebServer();

    public record Boot3OrderRecord(String orderId, int qty) {
    }

    public static class CustomMarker {
        private final String code;

        public CustomMarker(String code) {
            this.code = code;
        }

        public String getCode() {
            return code;
        }
    }

    public static class TrackingFastjsonConverter extends ForestFastjsonConverter {
        private final AtomicInteger encodeCalls = new AtomicInteger(0);

        @Override
        public String encodeToString(Object obj) {
            encodeCalls.incrementAndGet();
            return super.encodeToString(obj);
        }

        public int getEncodeCalls() {
            return encodeCalls.get();
        }
    }

    public static class BeanPriorityFastjsonConverter extends ForestFastjsonConverter {
    }

    public static class ContextOneConverter extends ForestFastjsonConverter {
    }

    @Configuration
    @EnableAutoConfiguration
    public static class YamlJacksonWithSpringObjectMapperConfig {
        @Bean
        public ObjectMapper customSpringObjectMapper() {
            ObjectMapper mapper = new ObjectMapper();
            mapper.configure(SerializationFeature.INDENT_OUTPUT, true);
            SimpleModule module = new SimpleModule();
            module.addSerializer(CustomMarker.class, new JsonSerializer<CustomMarker>() {
                @Override
                public void serialize(CustomMarker value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
                    gen.writeString("SPRING3_OM:" + value.getCode());
                }
            });
            mapper.registerModule(module);
            return mapper;
        }
    }

    @Configuration
    @EnableAutoConfiguration
    public static class YamlJacksonWithoutObjectMapperConfig {
    }

    @Configuration
    @EnableAutoConfiguration
    public static class EarlyLifecycleBeansConfig {

        @Bean
        public EarlyLifecycleProbe earlyLifecycleProbe(ForestConfiguration forestConfiguration) {
            return new EarlyLifecycleProbe(forestConfiguration);
        }

        @Bean
        public SmartLifecycleConsumerProbe smartLifecycleConsumerProbe(ForestConfiguration forestConfiguration) {
            return new SmartLifecycleConsumerProbe(forestConfiguration);
        }

        // 故意声明在消费方 Bean 之后，验证懒回调 + SmartInitializingSingleton 均能正确绑定
        @Bean
        public TrackingFastjsonConverter trackingFastjsonConverter() {
            return new TrackingFastjsonConverter();
        }
    }

    public static class EarlyLifecycleProbe implements InitializingBean {
        private final ForestConfiguration configuration;
        private volatile ForestJsonConverter converterInPostConstruct;
        private volatile ForestJsonConverter converterInAfterPropertiesSet;
        private volatile String postConstructResponse;

        public EarlyLifecycleProbe(ForestConfiguration configuration) {
            this.configuration = configuration;
        }

        @PostConstruct
        public void init() {
            this.converterInPostConstruct = configuration.getJsonConverter();
            String portProp = System.getProperty("issue34.boot3.mock.port");
            if (portProp != null) {
                this.postConstructResponse = configuration.post("http://127.0.0.1:" + portProp + "/post-construct")
                        .contentTypeJson()
                        .addBody(Collections.singletonMap("stage", "postConstruct"))
                        .executeAsString();
            }
        }

        @Override
        public void afterPropertiesSet() {
            this.converterInAfterPropertiesSet = configuration.getJsonConverter();
        }
    }

    public static class SmartLifecycleConsumerProbe implements SmartLifecycle {
        private final ForestConfiguration configuration;
        private final AtomicBoolean running = new AtomicBoolean(false);
        private final AtomicReference<ForestJsonConverter> converterInStart = new AtomicReference<>();
        private final AtomicReference<String> startResponse = new AtomicReference<>();

        public SmartLifecycleConsumerProbe(ForestConfiguration configuration) {
            this.configuration = configuration;
        }

        @Override
        public void start() {
            converterInStart.set(configuration.getJsonConverter());
            String portProp = System.getProperty("issue34.boot3.mock.port");
            if (portProp != null) {
                String resp = configuration.post("http://127.0.0.1:" + portProp + "/smart-lifecycle")
                        .contentTypeJson()
                        .addBody(Collections.singletonMap("stage", "smartLifecycle"))
                        .executeAsString();
                startResponse.set(resp);
            }
            running.set(true);
        }

        @Override
        public void stop() {
            running.set(false);
        }

        @Override
        public boolean isRunning() {
            return running.get();
        }
    }

    @Configuration
    @EnableAutoConfiguration
    public static class BeanOverYamlPriorityConfig {
        @Bean
        public BeanPriorityFastjsonConverter beanPriorityFastjsonConverter() {
            return new BeanPriorityFastjsonConverter();
        }
    }

    @Configuration
    @EnableAutoConfiguration
    public static class ContextOneConfig {
        @Bean
        public ContextOneConverter contextOneConverter() {
            return new ContextOneConverter();
        }
    }

    @Configuration
    @EnableAutoConfiguration
    public static class ContextTwoConfig {
    }

    private ConfigurableApplicationContext startContext(Class<?> configClass, String... props) {
        return new SpringApplicationBuilder(configClass)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .properties(props)
                .run();
    }

    @Test
    public void testYamlJacksonPreservesSpringObjectMapperAndDateFormat() {
        try (ConfigurableApplicationContext ctx = startContext(
                YamlJacksonWithSpringObjectMapperConfig.class,
                "forest.bean-id=forest3CfgSpringOm",
                "forest.converters.json.type=com.dtflys.forest.converter.json.ForestJacksonConverter",
                "forest.converters.json.parameters.dateFormat=yyyy/MM/dd HH:mm:ss"
        )) {
            ForestConfiguration cfg = ctx.getBean("forest3CfgSpringOm", ForestConfiguration.class);
            ObjectMapper springOm = ctx.getBean(ObjectMapper.class);
            ForestJsonConverter jsonConverter = cfg.getJsonConverter();
            assertThat(jsonConverter).isInstanceOf(ForestJacksonConverter.class);

            ForestJacksonConverter jackson = (ForestJacksonConverter) jsonConverter;
            assertThat(jackson.getMapper()).isNotSameAs(springOm);
            assertThat(jackson.getMapper().isEnabled(SerializationFeature.INDENT_OUTPUT)).isTrue();
            assertThat(jackson.encodeToString(new CustomMarker("boot3"))).isEqualTo("\"SPRING3_OM:boot3\"");
            assertThat(jackson.getDateFormat()).isEqualTo("yyyy/MM/dd HH:mm:ss");
        }
    }

    @Test
    public void testYamlJacksonFallsBackToZeroArgDefaultsWhenNoObjectMapperBeanPresent() {
        try (ConfigurableApplicationContext ctx = startContext(
                YamlJacksonWithoutObjectMapperConfig.class,
                "forest.bean-id=forest3CfgNoOm",
                "forest.converters.json.type=com.dtflys.forest.converter.json.ForestJacksonConverter"
        )) {
            ForestConfiguration cfg = ctx.getBean("forest3CfgNoOm", ForestConfiguration.class);
            ForestJsonConverter jsonConverter = cfg.getJsonConverter();
            assertThat(jsonConverter).isInstanceOf(ForestJacksonConverter.class);

            ForestJacksonConverter jackson = (ForestJacksonConverter) jsonConverter;
            assertThat(jackson.getMapper().isEnabled(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)).isFalse();
            assertThat(jackson.getMapper().getSerializationConfig().getDefaultPropertyInclusion().getValueInclusion())
                    .isEqualTo(JsonInclude.Include.NON_NULL);
        }
    }

    @Test
    public void testPostConstructInitializingBeanAndSmartLifecycleAllUseCustomBeanConverter() throws Exception {
        server.enqueue(new MockResponse().setBody("pc-ok"));
        server.enqueue(new MockResponse().setBody("sl-ok"));
        System.setProperty("issue34.boot3.mock.port", String.valueOf(server.getPort()));
        try (ConfigurableApplicationContext ctx = startContext(
                EarlyLifecycleBeansConfig.class,
                "forest.bean-id=forest3CfgLifecycle"
        )) {
            TrackingFastjsonConverter expected = ctx.getBean(TrackingFastjsonConverter.class);
            EarlyLifecycleProbe early = ctx.getBean(EarlyLifecycleProbe.class);
            SmartLifecycleConsumerProbe lifecycle = ctx.getBean(SmartLifecycleConsumerProbe.class);

            assertThat(early.converterInPostConstruct).isSameAs(expected);
            assertThat(early.converterInAfterPropertiesSet).isSameAs(expected);
            assertThat(early.postConstructResponse).isEqualTo("pc-ok");
            assertThat(lifecycle.converterInStart.get()).isSameAs(expected);
            assertThat(lifecycle.startResponse.get()).isEqualTo("sl-ok");
            assertThat(expected.getEncodeCalls()).isGreaterThanOrEqualTo(2);

            RecordedRequest r1 = server.takeRequest(5, TimeUnit.SECONDS);
            RecordedRequest r2 = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(r1.getPath()).isEqualTo("/post-construct");
            assertThat(r1.getBody().readUtf8()).contains("\"stage\":\"postConstruct\"");
            assertThat(r2.getPath()).isEqualTo("/smart-lifecycle");
            assertThat(r2.getBody().readUtf8()).contains("\"stage\":\"smartLifecycle\"");
        } finally {
            System.clearProperty("issue34.boot3.mock.port");
        }
    }

    @Test
    public void testBeanConverterTakesPrecedenceOverYamlConverter() {
        try (ConfigurableApplicationContext ctx = startContext(
                BeanOverYamlPriorityConfig.class,
                "forest.bean-id=forest3CfgPriority",
                "forest.converters.json.type=com.dtflys.forest.converter.json.ForestJacksonConverter"
        )) {
            ForestConfiguration cfg = ctx.getBean("forest3CfgPriority", ForestConfiguration.class);
            BeanPriorityFastjsonConverter beanConverter = ctx.getBean(BeanPriorityFastjsonConverter.class);
            assertThat(cfg.getJsonConverter()).isSameAs(beanConverter);
        }
    }

    @Test
    public void testDualContextIsolationAndContextClosedEventUnbinding() throws Exception {
        ConfigurableApplicationContext ctx1 = startContext(
                ContextOneConfig.class,
                "forest.bean-id=forest3CfgCtx1"
        );
        ConfigurableApplicationContext ctx2 = startContext(
                ContextTwoConfig.class,
                "forest.bean-id=forest3CfgCtx2",
                "forest.converters.json.type=com.dtflys.forest.converter.json.ForestJacksonConverter"
        );
        try {
            ForestConfiguration cfg1 = ctx1.getBean("forest3CfgCtx1", ForestConfiguration.class);
            ForestConfiguration cfg2 = ctx2.getBean("forest3CfgCtx2", ForestConfiguration.class);
            assertThat(cfg1.getJsonConverter()).isInstanceOf(ContextOneConverter.class);
            assertThat(cfg2.getJsonConverter()).isInstanceOf(ForestJacksonConverter.class);

            ctx1.close();
            assertThat(readConverterInitializer(cfg1)).isNull();
            assertThat(cfg2.getJsonConverter()).isInstanceOf(ForestJacksonConverter.class);
        } finally {
            if (ctx1.isActive()) {
                ctx1.close();
            }
            if (ctx2.isActive()) {
                ctx2.close();
            }
        }

        GenericApplicationContext ownCtx = new GenericApplicationContext();
        GenericApplicationContext foreignCtx = new GenericApplicationContext();
        ownCtx.refresh();
        foreignCtx.refresh();
        try {
            ForestConfiguration standaloneCfg = ForestConfiguration.createConfiguration();
            ConverterBeanListener listener = new ConverterBeanListener();
            listener.setForestConfiguration(standaloneCfg);
            listener.setApplicationContext(ownCtx);
            Runnable marker = () -> {};
            standaloneCfg.setConverterInitializer(marker);

            listener.onApplicationEvent(new ContextClosedEvent(foreignCtx));
            assertThat(readConverterInitializer(standaloneCfg)).isSameAs(marker);

            listener.onApplicationEvent(new ContextClosedEvent(ownCtx));
            assertThat(readConverterInitializer(standaloneCfg)).isNull();
        } finally {
            ownCtx.close();
            foreignCtx.close();
        }
    }

    @Test
    public void testCompileTimeJava17RecordSerializationInBoot3() {
        Boot3OrderRecord rec = new Boot3OrderRecord("ORD-2026", 3);
        ForestFastjsonConverter fj1 = new ForestFastjsonConverter();
        assertThat(fj1.encodeToString(rec)).isEqualTo("{\"orderId\":\"ORD-2026\",\"qty\":3}");

        ForestJacksonConverter jackson = new ForestJacksonConverter();
        assertThat(jackson.encodeToString(rec)).isEqualTo("{\"orderId\":\"ORD-2026\",\"qty\":3}");
    }

    private static Object readConverterInitializer(ForestConfiguration cfg) throws Exception {
        Field f = ForestConfiguration.class.getDeclaredField("converterInitializer");
        f.setAccessible(true);
        return f.get(cfg);
    }
}
