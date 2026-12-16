package com.dtflys.forest.springboot3.test;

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
 * Issue #35 Spring Boot 3 对称离线集成测试
 */
public class TestIssue35LogHandlerAndFormConvertor extends BaseSpringBootTest {

    @Rule
    public MockWebServer server = new MockWebServer();

    public static class SampleDependency {
        public String label() {
            return "boot3-dep";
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

    public interface Issue35Boot3Client {
        @Post("http://127.0.0.1:${0}/boot3-enabled")
        @LogEnabled(value = true)
        String callEnabledOnly(int port);

        @Post("http://127.0.0.1:${0}/boot3-method-handler")
        @LogHandler(DiCustomLogHandler.class)
        String callWithMethodLogHandler(int port);

        @Post("http://127.0.0.1:${0}/boot3-form-sub")
        @BodyType(type = "form", encoder = SpringFormConvertorSubclass.class)
        String postFormSub(int port, @Body FormDto dto);
    }

    @Configuration
    @EnableAutoConfiguration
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
                        "forest.bean-id=issue35Boot3YamlCfg",
                        "forest.log-handler=com.dtflys.forest.springboot3.test.TestIssue35LogHandlerAndFormConvertor$DiCustomLogHandler",
                        "demo.log.prefix=boot3-yaml"
                )
                .run()) {
            final ForestConfiguration cfg = ctx.getBean("issue35Boot3YamlCfg", ForestConfiguration.class);
            final DiCustomLogHandler handler = ctx.getBean(DiCustomLogHandler.class);
            assertThat(cfg.getLogHandler()).isSameAs(handler);
            assertThat(handler.getPrefix()).isEqualTo("boot3-yaml");
            assertThat(handler.getDependency()).isNotNull();
            assertThat(handler.getDependency().label()).isEqualTo("boot3-dep");

            final Issue35Boot3Client client = cfg.createInstance(Issue35Boot3Client.class);
            server.enqueue(new MockResponse().setBody("ok-enabled"));
            assertThat(client.callEnabledOnly(server.getPort())).isEqualTo("ok-enabled");
            assertThat(server.takeRequest(2, TimeUnit.SECONDS).getPath()).isEqualTo("/boot3-enabled");
            assertThat(handler.getCalls()).isEqualTo(1);

            server.enqueue(new MockResponse().setBody("ok-method"));
            assertThat(client.callWithMethodLogHandler(server.getPort())).isEqualTo("ok-method");
            assertThat(server.takeRequest(2, TimeUnit.SECONDS).getPath()).isEqualTo("/boot3-method-handler");
            assertThat(handler.getCalls()).isEqualTo(2);

            server.enqueue(new MockResponse().setBody("ok-form"));
            assertThat(client.postFormSub(server.getPort(), new FormDto("v3"))).isEqualTo("ok-form");
            final RecordedRequest req = server.takeRequest(2, TimeUnit.SECONDS);
            assertThat(req.getPath()).isEqualTo("/boot3-form-sub");
            assertThat(req.getBody().readUtf8()).contains("key=v3");
        }
    }

    @Test
    public void testAutoDiscoveryAndPrimaryDisambiguationAndMultipleAmbiguousFallback() {
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(AutoDiscoverBeanConfig.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .properties("forest.bean-id=issue35Boot3AutoCfg", "demo.log.prefix=boot3-auto")
                .run()) {
            final ForestConfiguration cfg = ctx.getBean("issue35Boot3AutoCfg", ForestConfiguration.class);
            final DiCustomLogHandler bean = ctx.getBean(DiCustomLogHandler.class);
            assertThat(cfg.getLogHandler()).isSameAs(bean);
            assertThat(bean.getPrefix()).isEqualTo("boot3-auto");

            final Issue35Boot3Client client = cfg.createInstance(Issue35Boot3Client.class);
            server.enqueue(new MockResponse().setBody("ok-auto"));
            assertThat(client.callEnabledOnly(server.getPort())).isEqualTo("ok-auto");
            assertThat(bean.getCalls()).isEqualTo(1);
        }

        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(MultiplePrimaryConfig.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .properties("forest.bean-id=issue35Boot3PrimaryCfg")
                .run()) {
            final ForestConfiguration cfg = ctx.getBean("issue35Boot3PrimaryCfg", ForestConfiguration.class);
            assertThat(cfg.getLogHandler()).isSameAs(ctx.getBean("primaryHandler"));
        }

        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(MultipleAmbiguousConfig.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .properties("forest.bean-id=issue35Boot3AmbiguousCfg")
                .run()) {
            final ForestConfiguration cfg = ctx.getBean("issue35Boot3AmbiguousCfg", ForestConfiguration.class);
            assertThat(cfg.getLogHandler()).isInstanceOf(DefaultLogHandler.class);
        }
    }

    @Test
    public void testBrokenSpringDiExceptionNotSwallowedByFallback() {
        assertThatThrownBy(() -> new SpringApplicationBuilder(BrokenBeanConfig.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .properties("forest.bean-id=issue35Boot3BrokenCfg")
                .run())
                .isInstanceOf(BeanCreationException.class);
    }
}
