package com.dtflys.forest.springboot.test;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.dtflys.forest.annotation.Get;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.config.ForestConfigurationCustomizer;
import com.dtflys.forest.converter.json.ForestFastjsonConverter;
import com.dtflys.forest.converter.json.ForestJacksonConverter;
import com.dtflys.forest.converter.json.JSONConverterSelector;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.spring.ConverterBeanListener;
import com.dtflys.forest.spring.ForestConfigurationCustomizerBeanListener;
import com.dtflys.forest.springboot.annotation.ForestScan;
import com.dtflys.forest.springboot.annotation.ForestScannerRegister;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.annotation.Order;

import javax.annotation.PostConstruct;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #38 Spring Boot 2 离线集成测试：
 * 1. forest.enabled=false（含启动类显式标注 @ForestScan）完全禁用自动装配与包扫描，不污染 ForestScannerRegister；
 * 2. forest.scan-enabled=false 保留 ForestConfiguration 等基础设施 Bean 但禁用接口扫描；
 * 3. ForestConfigurationCustomizer 按 @Order 排序回调且早于 ClientFactoryBean / @PostConstruct，且能覆写 JsonConverter 不误报 WARN；
 * 4. ContextClosedEvent 清理 configurationCustomizerInitializer 防内存泄漏，ROLE_INFRASTRUCTURE 注册完整；
 * 5. Customizer 存在循环/未完成依赖时快速失败，阻止发布未定制代理。
 */
public class TestIssue38SpringBootAutoConfig extends BaseSpringBootTest {

    @Rule
    public MockWebServer server = new MockWebServer();

    public interface ScannedBoot2Client {
        @Get("http://127.0.0.1:${port}/ping")
        String ping();
    }

    @Configuration
    @EnableAutoConfiguration
    @ForestScan(basePackageClasses = ScannedBoot2Client.class)
    public static class ScannedAppConfig {
    }

    @Configuration
    @EnableAutoConfiguration
    @ForestScan(basePackageClasses = ScannedBoot2Client.class)
    public static class CustomizerOrderConfig {

        @Bean
        public List<String> customizerTrace() {
            return new ArrayList<>();
        }

        @Bean
        @Order(2)
        public ForestConfigurationCustomizer secondCustomizer(List<String> trace) {
            return cfg -> {
                trace.add("order-2");
                cfg.setTimeout(6666);
                cfg.setJsonConverter(new ForestJacksonConverter());
            };
        }

        @Bean
        @Order(1)
        public ForestConfigurationCustomizer firstCustomizer(List<String> trace) {
            return cfg -> {
                trace.add("order-1");
                cfg.setTimeout(5555);
                cfg.setVariableValue("customTag", "v190");
            };
        }

        @Bean
        public EarlyConsumerBean earlyConsumerBean(ScannedBoot2Client client, ForestConfiguration cfg, List<String> trace) {
            return new EarlyConsumerBean(client, cfg, trace);
        }
    }

    public static class EarlyConsumerBean {
        private final ScannedBoot2Client client;
        private final ForestConfiguration configuration;
        private final List<String> trace;
        private int timeoutObservedInPostConstruct;

        public EarlyConsumerBean(ScannedBoot2Client client, ForestConfiguration configuration, List<String> trace) {
            this.client = client;
            this.configuration = configuration;
            this.trace = trace;
        }

        @PostConstruct
        public void init() {
            this.timeoutObservedInPostConstruct = configuration.getTimeout();
            trace.add("postConstruct-timeout=" + this.timeoutObservedInPostConstruct);
        }

        public int getTimeoutObservedInPostConstruct() {
            return timeoutObservedInPostConstruct;
        }

        public ScannedBoot2Client getClient() {
            return client;
        }
    }

    @Configuration
    @EnableAutoConfiguration
    @ForestScan(basePackageClasses = ScannedBoot2Client.class)
    public static class CircularCustomizerConfig {
        @Bean
        public ForestConfigurationCustomizer circularCustomizer(ScannedBoot2Client client) {
            return cfg -> cfg.setTimeout(7777);
        }
    }

    private Logger selectorLogger;
    private ListAppender<ILoggingEvent> selectorAppender;

    @Before
    public void setUp() throws Exception {
        ForestScannerRegister.cleanBackPackages();
        resetJsonSelectorWarnFlag();
        selectorLogger = (Logger) LoggerFactory.getLogger(JSONConverterSelector.class);
        selectorAppender = new ListAppender<>();
        selectorAppender.start();
        selectorLogger.addAppender(selectorAppender);
    }

    @After
    public void tearDown() throws Exception {
        if (selectorLogger != null && selectorAppender != null) {
            selectorLogger.detachAppender(selectorAppender);
            selectorAppender.stop();
        }
        ForestScannerRegister.cleanBackPackages();
        resetJsonSelectorWarnFlag();
    }

    private static void resetJsonSelectorWarnFlag() throws Exception {
        Method reset = JSONConverterSelector.class.getDeclaredMethod("resetMultiImplWarnedForTest");
        reset.setAccessible(true);
        reset.invoke(null);
    }

    @Test
    public void testForestEnabledFalseCompletelyDisablesAutoConfigAndForestScan() {
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(ScannedAppConfig.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .properties(
                        "forest.enabled=false",
                        "forest.bean-id=boot2DisabledCfg"
                )
                .run()) {
            assertThat(ctx.getBeansOfType(ForestConfiguration.class)).isEmpty();
            assertThat(ctx.getBeansOfType(ScannedBoot2Client.class)).isEmpty();
            assertThat(ForestScannerRegister.getBasePackages()).isEmpty();
            assertThat(ForestScannerRegister.getConfigurationId()).isNull();
        }
    }

    @Test
    public void testScanEnabledFalseDisablesClientScanButKeepsConfiguration() {
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(ScannedAppConfig.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .properties(
                        "forest.scan-enabled=false",
                        "forest.bean-id=boot2ScanDisabledCfg"
                )
                .run()) {
            ForestConfiguration cfg = ctx.getBean("boot2ScanDisabledCfg", ForestConfiguration.class);
            assertThat(cfg).isNotNull();
            assertThat(ctx.getBeansOfType(ScannedBoot2Client.class)).isEmpty();

            // 编程式创建代理仍可用
            server.enqueue(new MockResponse().setBody("pong-boot2"));
            cfg.setVariableValue("port", server.getPort());
            ScannedBoot2Client manualClient = cfg.createInstance(ScannedBoot2Client.class);
            assertThat(manualClient.ping()).isEqualTo("pong-boot2");
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testCustomizersRunInOrderBeforeClientProxyWithoutFalseJsonWarn() throws Exception {
        ConfigurableApplicationContext ctx = new SpringApplicationBuilder(CustomizerOrderConfig.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .properties("forest.bean-id=boot2CustomizerCfg")
                .run();
        try {
            ForestConfiguration cfg = ctx.getBean("boot2CustomizerCfg", ForestConfiguration.class);
            List<String> trace = (List<String>) ctx.getBean("customizerTrace");
            EarlyConsumerBean consumer = ctx.getBean(EarlyConsumerBean.class);

            // @Order(1) -> @Order(2) -> EarlyConsumerBean.@PostConstruct，且完成后回调已被清空
            assertThat(trace).containsExactly("order-1", "order-2", "postConstruct-timeout=6666");
            assertThat(consumer.getTimeoutObservedInPostConstruct()).isEqualTo(6666);
            assertThat(cfg.getTimeout()).isEqualTo(6666);
            assertThat(cfg.getVariableValue("customTag")).isEqualTo("v190");
            assertThat(cfg.getJsonConverter()).isInstanceOf(ForestJacksonConverter.class);
            assertThat(cfg.getConfigurationCustomizerInitializer()).isNull();

            // 显式指定 Customizer Bean 监听器角色为 ROLE_INFRASTRUCTURE
            BeanDefinition listenerBd = ctx.getBeanFactory().getBeanDefinition("boot2CustomizerCfg.forestConfigurationCustomizerBeanListener");
            assertThat(listenerBd.getRole()).isEqualTo(BeanDefinition.ROLE_INFRASTRUCTURE);

            // Customizer 已显式 setJsonConverter -> 零多实现 WARN 误报
            List<ILoggingEvent> warns = selectorAppender.list.stream()
                    .filter(e -> Level.WARN.equals(e.getLevel()))
                    .collect(Collectors.toList());
            assertThat(warns).isEmpty();

            // 执行真实客户端请求验证代理可用
            server.enqueue(new MockResponse().setBody("ok-boot2"));
            cfg.setVariableValue("port", server.getPort());
            assertThat(consumer.getClient().ping()).isEqualTo("ok-boot2");
            assertThat(server.takeRequest(2, TimeUnit.SECONDS).getPath()).isEqualTo("/ping");

            // 验证 ContextClosedEvent 防泄漏解绑（即便提前挂回回调）
            cfg.setConfigurationCustomizerInitializer(() -> {});
            ForestConfigurationCustomizerBeanListener listener = ctx.getBean(ForestConfigurationCustomizerBeanListener.class);
            listener.onApplicationEvent(new ContextClosedEvent(ctx));
            assertThat(cfg.getConfigurationCustomizerInitializer()).isNull();
        } finally {
            ctx.close();
        }
    }

    @Test
    public void testCircularCustomizerFailsFastWithoutPublishingUncustomizedProxy() {
        assertThatThrownBy(() -> new SpringApplicationBuilder(CircularCustomizerConfig.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .properties("forest.bean-id=boot2CircularCfg")
                .run())
                .isInstanceOf(BeansException.class)
                .hasRootCauseInstanceOf(ForestRuntimeException.class);
    }

    @Configuration
    @EnableAutoConfiguration
    @ForestScan(basePackageClasses = ScannedBoot2Client.class)
    public static class SafeLazyClientCustomizerConfig {
        @Bean
        public ForestConfigurationCustomizer safeCustomizer(ObjectProvider<ScannedBoot2Client> clientProvider) {
            return cfg -> {
                assertThat(clientProvider).isNotNull();
                cfg.setTimeout(4321);
            };
        }
    }

    @Test
    public void testObjectProviderInCustomizerWorksCleanly() {
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(SafeLazyClientCustomizerConfig.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .properties("forest.bean-id=boot2ProviderCfg")
                .run()) {
            ForestConfiguration cfg = ctx.getBean("boot2ProviderCfg", ForestConfiguration.class);
            assertThat(cfg.getTimeout()).isEqualTo(4321);
            assertThat(ctx.getBean(ScannedBoot2Client.class)).isNotNull();
        }
    }

    @Configuration
    @EnableAutoConfiguration
    @ForestScan(basePackageClasses = ScannedBoot2Client.class)
    public static class ConverterDependsOnClientWithCustomizerConfig {
        @Bean
        public ForestConfigurationCustomizer anyCustomizer() {
            return cfg -> cfg.setTimeout(9191);
        }

        @Bean
        public ForestFastjsonConverter clientDependentConverter(ScannedBoot2Client client) {
            assertThat(client).isNotNull();
            return new ForestFastjsonConverter();
        }
    }

    @Test
    public void testConverterDependingOnClientWhileCustomizerExistsFailsFast() {
        assertThatThrownBy(() -> new SpringApplicationBuilder(ConverterDependsOnClientWithCustomizerConfig.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .properties("forest.bean-id=boot2ConvCycleCfg")
                .run())
                .isInstanceOf(BeansException.class)
                .hasRootCauseInstanceOf(ForestRuntimeException.class);
    }

    @Test
    public void testConcurrentCustomizerExecutionRejectsPrematureProxyCreation() throws Exception {
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(ScannedAppConfig.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .properties(
                        "forest.scan-enabled=false",
                        "forest.bean-id=boot2ConcurrentCfg"
                )
                .run()) {
            final ForestConfiguration cfg = ForestConfiguration.createNewConfiguration("boot2ConcurrentListenerTest");
            final CountDownLatch entered = new CountDownLatch(1);
            final CountDownLatch release = new CountDownLatch(1);

            ctx.getBeanFactory().registerSingleton("slowCustomizer", (ForestConfigurationCustomizer) c -> {
                entered.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                c.setTimeout(8888);
            });

            ConverterBeanListener convListener = new ConverterBeanListener();
            convListener.setApplicationContext(ctx);
            convListener.setForestConfiguration(cfg);
            cfg.setConverterInitializer(convListener::ensureConvertersBound);

            ForestConfigurationCustomizerBeanListener customizerListener = new ForestConfigurationCustomizerBeanListener();
            customizerListener.setApplicationContext(ctx);
            customizerListener.setForestConfiguration(cfg);
            customizerListener.setConverterBeanListener(convListener);
            cfg.setConfigurationCustomizerInitializer(customizerListener::ensureCustomizersApplied);

            final AtomicReference<Throwable> t1Err = new AtomicReference<>();
            final Thread t1 = new Thread(() -> {
                try {
                    cfg.createInstance(ScannedBoot2Client.class);
                } catch (Throwable ex) {
                    t1Err.set(ex);
                }
            });
            t1.start();
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

            // 线程 1 执行 Customizer 期间，线程 2 不得跳过门禁构造未定制代理
            assertThatThrownBy(() -> cfg.createInstance(ScannedBoot2Client.class))
                    .isInstanceOf(ForestRuntimeException.class)
                    .hasMessageContaining("Concurrent");
            assertThat(cfg.getInstanceCache()).doesNotContainKey(ScannedBoot2Client.class);

            release.countDown();
            t1.join(5000);
            assertThat(t1Err.get()).isNull();
            assertThat(cfg.getTimeout()).isEqualTo(8888);
            assertThat(cfg.getInstanceCache()).containsKey(ScannedBoot2Client.class);
        }
    }
}
