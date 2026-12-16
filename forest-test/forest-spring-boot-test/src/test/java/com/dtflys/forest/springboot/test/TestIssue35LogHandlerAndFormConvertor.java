package com.dtflys.forest.springboot.test;

import com.dtflys.forest.annotation.Body;
import com.dtflys.forest.annotation.BodyType;
import com.dtflys.forest.annotation.LogEnabled;
import com.dtflys.forest.annotation.LogHandler;
import com.dtflys.forest.annotation.Post;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.converter.form.DefaultFormConvertor;
import com.dtflys.forest.logging.DefaultLogHandler;
import com.dtflys.forest.logging.ForestLogHandler;
import com.dtflys.forest.logging.RequestLogMessage;
import com.dtflys.forest.springboot.annotation.ForestScan;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.Rule;
import org.junit.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #35 Spring Boot 2 离线集成测试：
 * 1. forest.log-handler 指定自定义类时通过 Spring 容器获取，@Value/@Autowired 完整注入；
 * 2. 未在 YAML 指定时自动发现容器中唯一自定义 ForestLogHandler Bean（含 @LogEnabled 组合与多 Bean @Primary 消歧/降级）；
 * 3. 方法级 @LogHandler 延迟走 Spring DI，且 Spring Bean 创建失败时原样抛出真实异常不回退裸实例；
 * 4. DefaultFormConvertor 子类在 Spring Boot @BodyType(encoder=...) 环境下正常实例化。
 */
public class TestIssue35LogHandlerAndFormConvertor extends BaseSpringBootTest {

    @Rule
    public MockWebServer server = new MockWebServer();

    public static class SampleDependency {
        public String label() {
            return "injected-dep";
        }
    }

    public static class DiCustomLogHandler extends DefaultLogHandler {
        @Value("${demo.log.prefix:unset}")
        private String prefix;

        @Autowired
        private SampleDependency dependency;

        private final AtomicInteger calls = new AtomicInteger(0);

        @Override
        public void logRequest(RequestLogMessage requestLogMessage) {
            calls.incrementAndGet();
            super.logRequest(requestLogMessage);
        }

        public String getPrefix() {
            return prefix;
        }

        public SampleDependency getDependency() {
            return dependency;
        }

        public int getCalls() {
            return calls.get();
        }
    }

    public static class SecondaryLogHandler extends DefaultLogHandler {
    }

    public static class BrokenDiLogHandler extends DefaultLogHandler {
        public BrokenDiLogHandler() {
        }

        @Autowired
        private MissingDependency missing;
    }

    public interface MissingDependency {
    }

    public static class SpringFormConvertorSubclass extends DefaultFormConvertor {
        public SpringFormConvertorSubclass(ForestConfiguration configuration) {
            super(configuration);
        }
    }

    public static class FormDto {
        private final String key;

        public FormDto(String key) {
            this.key = key;
        }

        public String getKey() {
            return key;
        }
    }

    public interface Issue35BootClient {
        @Post("http://127.0.0.1:${0}/boot-enabled")
        @LogEnabled(value = true)
        String callEnabledOnly(int port);

        @Post("http://127.0.0.1:${0}/boot-method-handler")
        @LogHandler(DiCustomLogHandler.class)
        String callWithMethodLogHandler(int port);

        @Post("http://127.0.0.1:${0}/boot-form-sub")
        @BodyType(type = "form", encoder = SpringFormConvertorSubclass.class)
        String postFormSub(int port, @Body FormDto dto);

        @Post("http://127.0.0.1:${0}/boot-broken")
        @LogHandler(BrokenDiLogHandler.class)
        String callBrokenHandler(int port);
    }

    @Configuration
    @EnableAutoConfiguration
    @ForestScan("com.dtflys.forest.springboot.test")
    public static class YamlConfiguredLogHandlerConfig {
        @Bean
        public SampleDependency sampleDependency() {
            return new SampleDependency();
        }

        @Bean
        public DiCustomLogHandler diCustomLogHandler() {
            return new DiCustomLogHandler();
        }
    }

    @Configuration
    @EnableAutoConfiguration
    public static class AutoDiscoverBeanConfig {
        @Bean
        public SampleDependency sampleDependency() {
            return new SampleDependency();
        }

        @Bean
        public DiCustomLogHandler diCustomLogHandler() {
            return new DiCustomLogHandler();
        }
    }

    @Configuration
    @EnableAutoConfiguration
    public static class MultiplePrimaryConfig {
        @Bean
        public SampleDependency sampleDependency() {
            return new SampleDependency();
        }

        @Bean
        @Primary
        public DiCustomLogHandler primaryHandler() {
            return new DiCustomLogHandler();
        }

        @Bean
        public SecondaryLogHandler secondaryHandler() {
            return new SecondaryLogHandler();
        }
    }

    @Configuration
    @EnableAutoConfiguration
    public static class MultipleAmbiguousConfig {
        @Bean
        public SampleDependency sampleDependency() {
            return new SampleDependency();
        }

        @Bean
        public DiCustomLogHandler handlerOne() {
            return new DiCustomLogHandler();
        }

        @Bean
        public SecondaryLogHandler handlerTwo() {
            return new SecondaryLogHandler();
        }
    }

    @Configuration
    @EnableAutoConfiguration
    public static class BrokenBeanConfig {
        @Bean
        public BrokenDiLogHandler brokenDiLogHandler() {
            return new BrokenDiLogHandler();
        }
    }

    @Test
    public void testYamlLogHandlerSpringDiAndFormConvertorSubclass() throws Exception {
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(YamlConfiguredLogHandlerConfig.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .properties(
                        "forest.bean-id=issue35YamlCfg",
                        "forest.log-handler=com.dtflys.forest.springboot.test.TestIssue35LogHandlerAndFormConvertor$DiCustomLogHandler",
                        "demo.log.prefix=boot2-yaml"
                )
                .run()) {
            final ForestConfiguration cfg = ctx.getBean("issue35YamlCfg", ForestConfiguration.class);
            final DiCustomLogHandler handler = ctx.getBean(DiCustomLogHandler.class);
            assertThat(cfg.getLogHandler()).isSameAs(handler);
            assertThat(handler.getPrefix()).isEqualTo("boot2-yaml");
            assertThat(handler.getDependency()).isNotNull();
            assertThat(handler.getDependency().label()).isEqualTo("injected-dep");

            final Issue35BootClient client = cfg.createInstance(Issue35BootClient.class);
            server.enqueue(new MockResponse().setBody("ok-enabled"));
            assertThat(client.callEnabledOnly(server.getPort())).isEqualTo("ok-enabled");
            assertThat(server.takeRequest(2, TimeUnit.SECONDS).getPath()).isEqualTo("/boot-enabled");
            assertThat(handler.getCalls()).isEqualTo(1);

            server.enqueue(new MockResponse().setBody("ok-method"));
            assertThat(client.callWithMethodLogHandler(server.getPort())).isEqualTo("ok-method");
            assertThat(server.takeRequest(2, TimeUnit.SECONDS).getPath()).isEqualTo("/boot-method-handler");
            assertThat(handler.getCalls()).isEqualTo(2);

            server.enqueue(new MockResponse().setBody("ok-form"));
            assertThat(client.postFormSub(server.getPort(), new FormDto("v2"))).isEqualTo("ok-form");
            final RecordedRequest req = server.takeRequest(2, TimeUnit.SECONDS);
            assertThat(req.getPath()).isEqualTo("/boot-form-sub");
            assertThat(req.getBody().readUtf8()).contains("key=v2");
        }
    }

    @Test
    public void testAutoDiscoveryAndPrimaryDisambiguationAndMultipleAmbiguousFallback() {
        // 1. 仅注册唯一自定义 Bean 时自动发现并装配
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(AutoDiscoverBeanConfig.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .properties("forest.bean-id=issue35AutoCfg", "demo.log.prefix=auto-discovered")
                .run()) {
            final ForestConfiguration cfg = ctx.getBean("issue35AutoCfg", ForestConfiguration.class);
            final DiCustomLogHandler bean = ctx.getBean(DiCustomLogHandler.class);
            assertThat(cfg.getLogHandler()).isSameAs(bean);
            assertThat(bean.getPrefix()).isEqualTo("auto-discovered");

            final Issue35BootClient client = cfg.createInstance(Issue35BootClient.class);
            server.enqueue(new MockResponse().setBody("ok-auto"));
            assertThat(client.callEnabledOnly(server.getPort())).isEqualTo("ok-auto");
            assertThat(bean.getCalls()).isEqualTo(1);
        }

        // 2. 多 Bean 有 @Primary 时选中 @Primary
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(MultiplePrimaryConfig.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .properties("forest.bean-id=issue35PrimaryCfg")
                .run()) {
            final ForestConfiguration cfg = ctx.getBean("issue35PrimaryCfg", ForestConfiguration.class);
            assertThat(cfg.getLogHandler()).isSameAs(ctx.getBean("primaryHandler"));
        }

        // 3. 多 Bean 无 @Primary 时打告警并保留 DefaultLogHandler，不崩溃
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(MultipleAmbiguousConfig.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .properties("forest.bean-id=issue35AmbiguousCfg")
                .run()) {
            final ForestConfiguration cfg = ctx.getBean("issue35AmbiguousCfg", ForestConfiguration.class);
            assertThat(cfg.getLogHandler()).isInstanceOf(DefaultLogHandler.class);
        }
    }

    @Test
    public void testBrokenSpringDiExceptionNotSwallowedByFallback() {
        assertThatThrownBy(() -> new SpringApplicationBuilder(BrokenBeanConfig.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .properties("forest.bean-id=issue35BrokenCfg")
                .run())
                .isInstanceOf(BeanCreationException.class);
    }
}
