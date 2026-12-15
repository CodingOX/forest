package com.dtflys.forest.test.http;

import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.test.ForestClientTest;
import com.dtflys.forest.test.http.client.BaseReq2Client;
import com.dtflys.forest.test.http.client.BaseReqClient;
import com.dtflys.forest.test.http.client.BaseURLClient;
import com.dtflys.forest.test.http.client.BaseURLVarClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import static com.dtflys.forest.mock.MockServerRequest.mockRequest;
import static junit.framework.Assert.assertEquals;
import static junit.framework.Assert.assertNotNull;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * @author gongjun[jun.gong@thebeastshop.com]
 * @since 2017-05-17 16:12
 */
public class TestBaseReqClient extends ForestClientTest {

    public final static String EXPECTED = "{\"status\":\"ok\"}";

    public final static String USER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_12_6) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/73.0.3683.75 Safari/537.36";

    @Rule
    public MockWebServer server = new MockWebServer();

    private static ForestConfiguration configuration;

    private final BaseReqClient baseReqClient;

    private final BaseReq2Client baseReq2Client;

    private final BaseReq2Client.NoneBaseReqClient noneBaseReqClient;

    private final BaseURLClient baseURLClient;

    private final BaseURLVarClient baseURLVarClient;

    @Override
    public void afterRequests() {
    }

    @BeforeClass
    public static void prepareClient() {
        configuration = ForestConfiguration.createConfiguration();
    }

    public TestBaseReqClient(String backend, String jsonConverter) {
        super(backend, jsonConverter, configuration);
        configuration.var("serverName", server.getHostName());
        configuration.setVariableValue("baseURL", "http://localhost:5000/");
        configuration.setVariableValue("userAgent", USER_AGENT);
        configuration.setVariableValue("port", server.getPort());
        configuration.setVariableValue("baseURL", "http://localhost:" + server.getPort());
        baseReqClient = configuration.createInstance(BaseReqClient.class);
        baseReq2Client = configuration.createInstance(BaseReq2Client.class);
        noneBaseReqClient = configuration.createInstance(BaseReq2Client.NoneBaseReqClient.class);
        baseURLClient = configuration.createInstance(BaseURLClient.class);
        baseURLVarClient = configuration.createInstance(BaseURLVarClient.class);
    }


    @Test
    public void testBaseGet() {
        server.enqueue(new MockResponse().setBody(EXPECTED));
        assertThat(baseReqClient.simpleGet((data, request, response) -> {
            String userAgent = response.getRequest().getHeaderValue("User-Agent");
            assertNotNull(userAgent);
            assertEquals(USER_AGENT, userAgent);
        }, "UTF-8"))
            .isNotNull()
            .isEqualTo(EXPECTED);
        mockRequest(server)
            .assertMethodEquals("GET")
            .assertPathEquals("/base/hello/user")
            .assertHeaderEquals("Accept-Charset", "UTF-8")
            .assertHeaderEquals("Accept", "text/plain")
            .assertHeaderEquals("User-Agent", USER_AGENT);
    }

    @Test
    public void testBaseGetWithoutBaseUrl() {
        server.enqueue(new MockResponse().setBody(EXPECTED));
        assertThat(baseReqClient.simpleGetWithoutBaseUrl((data, request, response) -> {
            String userAgent = response.getRequest().getHeaderValue("User-Agent");
            assertNotNull(userAgent);
            assertEquals(USER_AGENT, userAgent);
        }, "GBK"))
            .isNotNull()
            .isEqualTo(EXPECTED);
        mockRequest(server)
                .assertMethodEquals("GET")
                .assertPathEquals("/hello/user")
                .assertHeaderEquals("Accept-Charset", "GBK")
                .assertHeaderEquals("Accept", "text/plain")
                .assertHeaderEquals("User-Agent", USER_AGENT);
    }


    @Test
    public void testBaseGetWithEmptyUrl() {
        server.enqueue(new MockResponse().setBody(EXPECTED));
        ForestResponse response = baseReqClient.simpleGetWithEmptyPath("UTF-8");
        assertThat(response)
            .isNotNull()
            .extracting(ForestResponse::isSuccess, ForestResponse::getContent)
            .contains(true, EXPECTED);
        ForestRequest request = response.getRequest();
        assertThat(request.getConnectTimeout()).isEqualTo(3000);
        assertThat(request.getReadTimeout()).isEqualTo(4000);
        assertThat(request.host()).isEqualTo(server.getHostName());
        mockRequest(server)
                .assertMethodEquals("GET")
                .assertPathEquals("/base")
                .assertHeaderEquals("Accept-Charset", "UTF-8")
                .assertHeaderEquals("Accept", "text/plain")
                .assertHeaderEquals("User-Agent", USER_AGENT);
    }

    @Test
    public void testBaseTimeout() {
        server.enqueue(new MockResponse().setBody(EXPECTED).setBodyDelay(3800, TimeUnit.MILLISECONDS));
        ForestRequest request = baseReqClient.testBaseTimeout("UTF-8");
        assertThat(request.getReadTimeout()).isEqualTo(4000);
        assertThat(request.getConnectTimeout()).isEqualTo(3000);
        String result = request.executeAsString();
        assertThat(result).isNotNull().isEqualTo(EXPECTED);
    }

    @Test
    public void testBaseTimeoutWithInterceptor() {
        server.enqueue(new MockResponse().setBody(EXPECTED));
        String result = baseReqClient.testBaseTimeoutWithInterceptor("UTF-8");
        assertThat(result).isNotNull().isEqualTo(EXPECTED);
    }


    @Test
    public void testBaseURL() {
        server.enqueue(new MockResponse().setBody(EXPECTED));
        assertThat(baseURLClient.simpleGet())
            .isNotNull()
            .isEqualTo(EXPECTED);
        mockRequest(server)
                .assertMethodEquals("GET")
                .assertPathEquals("/hello/user")
                .assertHeaderEquals("Accept", "text/plain");
    }

    @Test
    public void testBaseURL_emptyPath() {
        server.enqueue(new MockResponse().setBody(EXPECTED));
        assertThat(baseURLClient.emptyPathGet())
                .isNotNull()
                .isEqualTo(EXPECTED);
        mockRequest(server)
                .assertMethodEquals("GET")
                .assertPathEquals("/");
    }


    @Test
    public void testBaseURLVar() {
        server.enqueue(new MockResponse().setBody(EXPECTED));
        assertThat(baseURLVarClient.simpleGet())
                .isNotNull()
                .isEqualTo(EXPECTED);
        mockRequest(server)
                .assertMethodEquals("GET")
                .assertPathEquals("/hello/user")
                .assertHeaderEquals("Accept", "text/plain");
    }

    @Test
    public void testBaidu() throws IOException {
        // 验证方法上的绝对 URL 不会继承接口 @Address(basePath) 的 host/port，且离线执行不依赖公网
        ForestRequest<String> request = baseURLClient.baidu();
        assertThat(request.getUrl()).isEqualTo("http://www.baidu.com");
        assertThat(request.getPort()).isEqualTo(80);

        MockWebServer overrideServer = new MockWebServer();
        overrideServer.start();
        try {
            overrideServer.enqueue(new MockResponse().setBody(EXPECTED));
            configuration.setVariableValue("overridePort", overrideServer.getPort());
            String ret = baseURLClient.overrideBasePath();
            assertThat(ret).isEqualTo(EXPECTED);
            assertThat(server.getRequestCount()).isZero();
            mockRequest(overrideServer)
                    .assertMethodEquals("GET")
                    .assertPathEquals("/override");
        } finally {
            overrideServer.shutdown();
        }
    }

    @Test
    public void testCustomBaseURL() {
        ForestRequest<?> request = baseReq2Client.test();
        assertThat(request).isNotNull();
        assertThat(request.urlString()).isEqualTo("http://www.xxxx.com/test");
        assertThat(request.host()).isEqualTo("www.xxxx.com");
    }

    @Test
    public void testNoneBaseURL() {
        server.enqueue(new MockResponse().setBody(EXPECTED));
        ForestRequest<?> request = noneBaseReqClient.test();
        request.port(server.getPort());

        assertThat(request.urlString()).isEqualTo("/test");
        assertThat(request.host()).isNull();

        assertThat(request).isNotNull();
        String res = request.execute(String.class);
        assertThat(res).isNotNull().isEqualTo(EXPECTED);

        mockRequest(server)
                .assertMethodEquals("GET")
                .assertPathEquals("/test");

    }


}
