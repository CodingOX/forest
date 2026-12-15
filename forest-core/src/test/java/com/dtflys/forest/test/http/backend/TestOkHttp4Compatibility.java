package com.dtflys.forest.test.http.backend;

import com.dtflys.forest.backend.okhttp3.OkHttp3Backend;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.http.ForestProxy;
import com.dtflys.forest.http.ForestResponse;
import okhttp3.OkHttp;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * OkHttp 4.12.x 升级与 Kotlin 非空边界专项回归测试（Issue #1）
 */
public class TestOkHttp4Compatibility {

    @Rule
    public MockWebServer server = new MockWebServer();

    private ForestConfiguration configuration;

    @Before
    public void setUp() {
        configuration = ForestConfiguration.createConfiguration();
        configuration.setBackendName(OkHttp3Backend.NAME);
        configuration.setCacheEnabled(false);
        configuration.setRetryCount(0);
    }

    @After
    public void tearDown() {
        configuration = null;
    }

    @Test
    public void testOkHttpRuntimeVersionIs412() {
        assertThat(OkHttp.VERSION).startsWith("4.12.");
    }

    @Test
    public void testEmptyBodyPostWithOkHttp4() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("empty-ok"));

        ForestResponse<String> response = configuration.post("http://localhost:" + server.getPort() + "/empty")
                .execute(ForestResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(200);
        assertThat(response.getContent()).isEqualTo("empty-ok");

        RecordedRequest recorded = server.takeRequest();
        assertThat(recorded.getMethod()).isEqualTo("POST");
        assertThat(recorded.getBodySize()).isEqualTo(0L);
    }

    @Test
    public void testStringAndBinaryBodyWithoutContentTypeDoesNotThrowKotlinNpe() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("text-ok"));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("bin-ok"));

        // 未显式指定 Content-Type 时，OkHttp 4 MediaType.parse 不可传入 null
        String textRes = configuration.post("http://localhost:" + server.getPort() + "/text")
                .charset("UTF-8")
                .addBody("hello-okhttp4")
                .executeAsString();
        assertThat(textRes).isEqualTo("text-ok");

        RecordedRequest textReq = server.takeRequest();
        assertThat(textReq.getBody().readUtf8()).isEqualTo("hello-okhttp4");

        byte[] payload = "binary-payload".getBytes(StandardCharsets.UTF_8);
        String binRes = configuration.post("http://localhost:" + server.getPort() + "/bin")
                .addBody(payload)
                .executeAsString();
        assertThat(binRes).isEqualTo("bin-ok");

        RecordedRequest binReq = server.takeRequest();
        assertThat(binReq.getBody().readByteArray()).isEqualTo(payload);
    }

    @Test
    public void testHttpProxyAuthenticatorNullSafeWithOkHttp4() throws Exception {
        // 首次返回 407 触发 OkHttp 4 proxyAuthenticator，二次返回 200
        server.enqueue(new MockResponse()
                .setResponseCode(407)
                .addHeader("Proxy-Authenticate", "Basic realm=\"test\""));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("proxy-header-ok"));

        // 场景 1：代理仅配置自定义 Header、username/password 均为 null（不能触发 Credentials.basic 的 Kotlin NPE）
        ForestProxy headerOnlyProxy = ForestProxy.http("localhost", server.getPort())
                .addHeader("X-Proxy-Token", "secret-token");

        ForestResponse<String> res1 = configuration.get("http://example.invalid/proxy-test")
                .proxy(headerOnlyProxy)
                .execute(ForestResponse.class);
        assertThat(res1.getStatusCode()).isEqualTo(200);
        assertThat(res1.getContent()).isEqualTo("proxy-header-ok");

        server.takeRequest(); // 407 initial
        RecordedRequest authedReq1 = server.takeRequest();
        assertThat(authedReq1.getHeader("X-Proxy-Token")).isEqualTo("secret-token");
        assertThat(authedReq1.getHeader("Proxy-Authorization")).isNull();

        // 场景 2：代理配置了 username 但 password 为 null（不能触发 Credentials.basic 的 Kotlin NPE）
        server.enqueue(new MockResponse()
                .setResponseCode(407)
                .addHeader("Proxy-Authenticate", "Basic realm=\"test\""));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("proxy-user-ok"));

        ForestProxy nullPassProxy = ForestProxy.http("localhost", server.getPort())
                .username("alice")
                .password(null);
        ForestResponse<String> res2 = configuration.get("http://example.invalid/proxy-user")
                .proxy(nullPassProxy)
                .execute(ForestResponse.class);
        assertThat(res2.getStatusCode()).isEqualTo(200);
        assertThat(res2.getContent()).isEqualTo("proxy-user-ok");

        server.takeRequest(); // 407 initial
        RecordedRequest authedReq2 = server.takeRequest();
        assertThat(authedReq2.getHeader("Proxy-Authorization")).startsWith("Basic ");
    }

    @Test
    public void testMultipartUploadAndLoggingWithOkHttp4AndOkio3() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("upload-ok"));

        String res = configuration.post("http://localhost:" + server.getPort() + "/upload")
                .contentTypeMultipartFormData()
                .logEnabled(true)
                .logRequest(true)
                .logRequestBody(true)
                .addFile("file", "中文测试.txt".getBytes(StandardCharsets.UTF_8), "中文测试.txt")
                .addBody("note", "okhttp4")
                .executeAsString();

        assertThat(res).isEqualTo("upload-ok");

        RecordedRequest recorded = server.takeRequest();
        String rawBody = recorded.getBody().readUtf8();
        assertThat(rawBody).contains("okhttp4");
        assertThat(rawBody).contains("filename*=");
    }
}
