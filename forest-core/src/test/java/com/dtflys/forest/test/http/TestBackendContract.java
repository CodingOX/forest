package com.dtflys.forest.test.http;

import com.dtflys.forest.Forest;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.http.ForestHeader;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.test.ForestClientTest;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okio.Buffer;
import org.apache.commons.io.IOUtils;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * HTTP 后端契约一致性测试套件。
 *
 * <p>继承 {@link ForestClientTest} 自动在 httpclient / okhttp3 后端及多 JSON 转换器组合下运行，
 * 集中校验空响应体、HEAD、编码优先级、流式连接复用、重试边界、非 2xx 响应体保留与多值响应头，
 * 作为后续升级底层 HTTP 引擎及新增 JDK HttpClient 后端的统一验收基线。</p>
 */
public class TestBackendContract extends ForestClientTest {

    @Rule
    public MockWebServer server = new MockWebServer();

    private static ForestConfiguration configuration;

    @BeforeClass
    public static void prepareConfig() {
        configuration = ForestConfiguration.createConfiguration();
        // 避免不同测试之间的连接池与缓存干扰，同时启用较小连接上限便于验证流关闭后的连接复用
        configuration.setMaxConnections(4);
        configuration.setMaxRouteConnections(4);
        configuration.setTimeout(3000);
    }

    public TestBackendContract(String backend, String jsonConverter) {
        super(backend, jsonConverter, configuration);
    }

    @Test
    public void testEmptyBodyStatusCodes() {
        server.enqueue(new MockResponse().setResponseCode(204));
        server.enqueue(new MockResponse().setResponseCode(304));

        ForestResponse<String> res204 = configuration.delete("http://localhost:{}/items/1", server.getPort())
                .executeAsResponse();
        assertThat(res204.getStatusCode()).isEqualTo(204);
        assertThat(res204.isSuccess()).isTrue();

        ForestResponse<String> res304 = configuration.get("http://localhost:{}/items/1", server.getPort())
                .addHeader("If-None-Match", "\"etag-1\"")
                .executeAsResponse();
        assertThat(res304.getStatusCode()).isEqualTo(304);
    }

    @Test
    public void testHeadRequestReturnsHeadersWithoutBody() throws InterruptedException {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Length", "10240")
                .addHeader("X-Resource-Version", "v2"));

        ForestResponse<String> response = configuration.head("http://localhost:{}/resource", server.getPort())
                .executeAsResponse();

        assertThat(response.getStatusCode()).isEqualTo(200);
        assertThat(response.getHeaderValue("X-Resource-Version")).isEqualTo("v2");
        RecordedRequest recorded = server.takeRequest();
        assertThat(recorded.getMethod()).isEqualTo("HEAD");
    }

    @Test
    public void testResponseCharsetHeaderOverridesDefaultUtf8() {
        String expected = "中文编码契约验证-GBK";
        byte[] gbkBytes = expected.getBytes(Charset.forName("GBK"));
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/plain; charset=GBK")
                .setBody(new Buffer().write(gbkBytes)));

        String body = configuration.get("http://localhost:{}/gbk", server.getPort())
                .charset("UTF-8")
                .executeAsString();

        assertThat(body).isEqualTo(expected);
    }

    @Test
    public void testExecuteAsStreamRepeatedlyReusesConnections() {
        int rounds = 10;
        byte[] payload = "0123456789abcdef-stream-contract-payload".getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < rounds; i++) {
            server.enqueue(new MockResponse().setResponseCode(200).setBody(new Buffer().write(payload)));
        }

        // maxRouteConnections=4，连续 10 次流式读取（交替全量读与仅读前 8 字节提前结束）不得耗尽连接池
        for (int i = 0; i < rounds; i++) {
            final boolean readPartial = (i % 2 == 1);
            byte[] read = configuration.get("http://localhost:{}/stream/{}", server.getPort(), i)
                    .executeAsStream((in, req, res) -> {
                        try {
                            if (readPartial) {
                                byte[] head = new byte[8];
                                int n = in.read(head);
                                assertThat(n).isEqualTo(8);
                                return head;
                            }
                            return IOUtils.toByteArray(in);
                        } catch (IOException e) {
                            throw new RuntimeException(e);
                        }
                    });
            if (readPartial) {
                assertThat(new String(read, StandardCharsets.UTF_8)).isEqualTo("01234567");
            } else {
                assertThat(read).isEqualTo(payload);
            }
        }
        assertThat(server.getRequestCount()).isEqualTo(rounds);
    }

    @Test
    public void testRetryOn503RecoversAndStopsAtMaxRetryCount() {
        // 场景 A：前 2 次 503，第 3 次 200 -> maxRetryCount=2 时精准成功
        server.enqueue(new MockResponse().setResponseCode(503).setBody("busy-1"));
        server.enqueue(new MockResponse().setResponseCode(503).setBody("busy-2"));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("recovered"));

        String recovered = configuration.get("http://localhost:{}/retry-ok", server.getPort())
                .maxRetryCount(2)
                .maxRetryInterval(10)
                .retryWhen((req, res) -> res.getStatusCode() == 503)
                .executeAsString();
        assertThat(recovered).isEqualTo("recovered");

        // 场景 B：持续 503 -> 总请求数应严格等于 1 + maxRetryCount(=2) = 3
        server.enqueue(new MockResponse().setResponseCode(503).setBody("still-busy-1"));
        server.enqueue(new MockResponse().setResponseCode(503).setBody("still-busy-2"));
        server.enqueue(new MockResponse().setResponseCode(503).setBody("still-busy-3"));

        AtomicInteger errorCount = new AtomicInteger(0);
        ForestResponse<String> failedRes = configuration.get("http://localhost:{}/retry-fail", server.getPort())
                .maxRetryCount(2)
                .maxRetryInterval(10)
                .retryWhen((req, res) -> res.getStatusCode() == 503)
                .onError((ex, req, res) -> errorCount.incrementAndGet())
                .executeAsResponse();

        assertThat(failedRes.getStatusCode()).isEqualTo(503);
        assertThat(failedRes.isError()).isTrue();
        assertThat(errorCount.get()).isEqualTo(1);
        assertThat(server.getRequestCount()).isEqualTo(6);
    }

    @Test
    public void testErrorStatusPreservesResponseBodyAndStatusCode() {
        String errorJson = "{\"code\":\"INVALID_PARAM\",\"message\":\"bad request\"}";
        server.enqueue(new MockResponse()
                .setResponseCode(400)
                .setHeader("Content-Type", "application/json; charset=UTF-8")
                .setBody(errorJson));

        ForestResponse<String> response = configuration.post("http://localhost:{}/validate", server.getPort())
                .contentTypeJson()
                .addBody("{\"a\":1}")
                .onError((ex, req, res) -> {
                    // 显式吞掉默认抛出行为以校验响应体保留能力
                })
                .executeAsResponse();

        assertThat(response.getStatusCode()).isEqualTo(400);
        assertThat(response.isError()).isTrue();
        assertThat(response.getContent()).isEqualTo(errorJson);
    }

    @Test
    public void testMultiValueResponseHeadersAndCustomRequestHeaders() throws InterruptedException {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .addHeader("X-Trace", "hop-1")
                .addHeader("X-Trace", "hop-2")
                .addHeader("Set-Cookie", "sid=abc; Path=/")
                .addHeader("Set-Cookie", "theme=dark; Path=/")
                .setBody("ok"));

        ForestResponse<String> response = configuration.get("http://localhost:{}/headers", server.getPort())
                .addHeader("X-Client-Id", "forest-contract")
                .addHeader("X-Request-Seq", "42")
                .executeAsResponse();

        assertThat(response.getStatusCode()).isEqualTo(200);
        List<String> traces = response.getHeaders("X-Trace").stream()
                .map(ForestHeader::getValue)
                .collect(Collectors.toList());
        assertThat(traces).containsExactly("hop-1", "hop-2");

        List<String> cookies = response.getHeaders("Set-Cookie").stream()
                .map(ForestHeader::getValue)
                .collect(Collectors.toList());
        assertThat(cookies).hasSize(2);

        RecordedRequest recorded = server.takeRequest();
        assertThat(recorded.getHeader("X-Client-Id")).isEqualTo("forest-contract");
        assertThat(recorded.getHeader("X-Request-Seq")).isEqualTo("42");
    }
}
