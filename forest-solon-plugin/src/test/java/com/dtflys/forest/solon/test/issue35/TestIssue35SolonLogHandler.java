package com.dtflys.forest.solon.test.issue35;

import com.dtflys.forest.annotation.Body;
import com.dtflys.forest.annotation.BodyType;
import com.dtflys.forest.annotation.LogEnabled;
import com.dtflys.forest.annotation.LogHandler;
import com.dtflys.forest.annotation.Post;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.converter.form.DefaultFormConvertor;
import com.dtflys.forest.logging.DefaultLogHandler;
import com.dtflys.forest.logging.ForestLogHandler;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.noear.solon.annotation.Import;
import org.noear.solon.annotation.Inject;
import org.noear.solon.test.SolonJUnit4ClassRunner;
import org.noear.solon.test.SolonTest;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #35 Solon 离线集成测试：
 * 1. 验证 forest.log-handler 从 Solon DI 容器解析，@Inject 属性与依赖 Bean 完整注入；
 * 2. 验证 @LogEnabled 与方法级 @LogHandler 均命中 Solon DI 容器管理的 LogHandler；
 * 3. 验证 DefaultFormConvertor 子类在 SolonObjectFactory 下正常实例化与表单编码。
 */
@RunWith(SolonJUnit4ClassRunner.class)
@Import(scanPackages = {"com.dtflys.forest.solon.test.issue35"})
@SolonTest(env = "issue35")
public class TestIssue35SolonLogHandler {

    @Rule
    public MockWebServer server = new MockWebServer();

    @Inject
    private ForestConfiguration forestConfiguration;

    @Inject
    private SolonDiLogHandler solonDiLogHandler;

    public static class SolonFormConvertorSubclass extends DefaultFormConvertor {
        public SolonFormConvertorSubclass(ForestConfiguration configuration) {
            super(configuration);
        }
    }

    public static class SolonFormDto {
        private final String item;

        public SolonFormDto(String item) {
            this.item = item;
        }

        public String getItem() {
            return item;
        }
    }

    public interface Issue35SolonClient {
        @Post("http://127.0.0.1:${0}/solon-enabled")
        @LogEnabled(value = true)
        String callEnabledOnly(int port);

        @Post("http://127.0.0.1:${0}/solon-method")
        @LogHandler(SolonDiLogHandler.class)
        String callMethodHandler(int port);

        @Post("http://127.0.0.1:${0}/solon-form")
        @BodyType(type = "form", encoder = SolonFormConvertorSubclass.class)
        String postFormSub(int port, @Body SolonFormDto dto);
    }

    @Test
    public void testSolonLogHandlerDiAndFormConvertorSubclass() throws Exception {
        final ForestLogHandler activeHandler = forestConfiguration.getLogHandler();
        assertThat(activeHandler).isSameAs(solonDiLogHandler);
        assertThat(solonDiLogHandler.getPrefix()).isEqualTo("solon-yaml-injected");
        assertThat(solonDiLogHandler.getLogDep()).isNotNull();
        assertThat(solonDiLogHandler.getLogDep().marker()).isEqualTo("solon-dep-ok");

        final int beforeCalls = solonDiLogHandler.getCalls();
        final Issue35SolonClient client = forestConfiguration.createInstance(Issue35SolonClient.class);

        server.enqueue(new MockResponse().setBody("solon-ok-1"));
        assertThat(client.callEnabledOnly(server.getPort())).isEqualTo("solon-ok-1");
        assertThat(server.takeRequest(2, TimeUnit.SECONDS).getPath()).isEqualTo("/solon-enabled");
        assertThat(solonDiLogHandler.getCalls()).isEqualTo(beforeCalls + 1);

        server.enqueue(new MockResponse().setBody("solon-ok-2"));
        assertThat(client.callMethodHandler(server.getPort())).isEqualTo("solon-ok-2");
        assertThat(server.takeRequest(2, TimeUnit.SECONDS).getPath()).isEqualTo("/solon-method");
        assertThat(solonDiLogHandler.getCalls()).isEqualTo(beforeCalls + 2);

        server.enqueue(new MockResponse().setBody("solon-form-ok"));
        assertThat(client.postFormSub(server.getPort(), new SolonFormDto("abc"))).isEqualTo("solon-form-ok");
        final RecordedRequest req = server.takeRequest(2, TimeUnit.SECONDS);
        assertThat(req.getPath()).isEqualTo("/solon-form");
        assertThat(req.getBody().readUtf8()).contains("item=abc");

        // 非 DI 类仍正常回退到 DefaultLogHandler 契约之外的类
        assertThat(forestConfiguration.getForestObjectFactory().isReady()).isTrue();
        assertThat(forestConfiguration.getForestObjectFactory().getObject(DefaultLogHandler.class, forestConfiguration))
                .isNotNull();
    }
}
