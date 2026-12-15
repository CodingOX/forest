package com.dtflys.forest.test.http;

import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.test.ForestClientTest;
import com.dtflys.forest.test.http.client.HeadClient;
import com.dtflys.forest.test.model.TestHeaders;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static com.dtflys.forest.mock.MockServerRequest.mockRequest;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * @author gongjun[jun.gong@thebeastshop.com]
 * @since 2017-05-11 17:50
 */
public class TestHeadClient extends ForestClientTest {

    @Rule
    public MockWebServer server = new MockWebServer();

    private static ForestConfiguration configuration;

    private static HeadClient headClient;

    private ThreadLocal<String> accessTokenLocal = new ThreadLocal<>();


    @BeforeClass
    public static void prepareClient() {
        configuration = ForestConfiguration.createConfiguration();
    }

    @Override
    public void afterRequests() {
    }

    public TestHeadClient(String backend, String jsonConverter) {
        super(backend, jsonConverter, configuration);
        configuration.setVariableValue("port", server.getPort());
        headClient = configuration.createInstance(HeadClient.class);
    }

    /**
     * 构造符合 HTTP 规范的无消息体 HEAD 响应。
     * <p>HEAD 响应若强行写入 body，MockWebServer 会把多余字节发送到 TCP 缓冲区；
     * HttpClient 遵循规范不读取 HEAD body 并将连接归还全局连接池，后续测试若复用到同一临时端口，
     * 会因残留字节绕过 isStale() 检测而抛出 ClientProtocolException。</p>
     */
    private static MockResponse emptyHeadResponse() {
        return new MockResponse().setHeader("Content-Length", "0");
    }


    @Test
    public void testHeadHelloUser() {
        server.enqueue(emptyHeadResponse());
        headClient.headHelloUser();
        mockRequest(server)
                .assertMethodEquals("HEAD")
                .assertPathEquals("/hello/user")
                .assertHeaderEquals("Accept", "text/plain")
                .assertHeaderEquals("accessToken", "11111111")
                .assertHeaderEquals("test", "testquery:dsds")
                .assertHeaderEquals("test2", "testquery2: dsds")
                .assertQueryEquals("username", "foo");
    }

    @Test
    public void testHeadHelloUser2() {
        server.enqueue(emptyHeadResponse());
        headClient.headHelloUser("text/plain", "11111111");
        mockRequest(server)
                .assertMethodEquals("HEAD")
                .assertPathEquals("/hello/user")
                .assertHeaderEquals("Accept", "text/plain")
                .assertHeaderEquals("accessToken", "11111111")
                .assertHeaderEquals("test", "testquery:dsds")
                .assertHeaderEquals("test2", "testquery2: dsds")
                .assertQueryEquals("username", "foo");
    }

    @Test
    public void testHeadHelloUser_lazy() {
        server.enqueue(emptyHeadResponse());
        headClient.headHelloUser_Lazy("text/plain", req -> "11111111");
        mockRequest(server)
                .assertMethodEquals("HEAD")
                .assertPathEquals("/hello/user")
                .assertHeaderEquals("Accept", "text/plain")
                .assertHeaderEquals("accessToken", "11111111")
                .assertHeaderEquals("test", "testquery:dsds")
                .assertHeaderEquals("test2", "testquery2: dsds")
                .assertQueryEquals("username", "foo");
    }


    @Test
    public void testHeadHelloUser2WithDefaultHeaders() {
        server.enqueue(emptyHeadResponse());
        headClient.headHelloUserWithDefaultHeaders(null, null);
        mockRequest(server)
                .assertMethodEquals("HEAD")
                .assertPathEquals("/hello/user")
                .assertHeaderEquals("Accept", "text/plain")
                .assertHeaderEquals("accessToken", "11111111")
                .assertHeaderEquals("test", "testquery:dsds")
                .assertHeaderEquals("test2", "testquery2: dsds")
                .assertQueryEquals("username", "foo");
    }

    @Test
    public void testSimpleHead() {
        server.enqueue(emptyHeadResponse());
        accessTokenLocal.set("11111111");
        assertThat(headClient.simpleHead(accessTokenLocal.get(), "testquery:dsds", "testquery2: dsds"))
            .isNull();
        mockRequest(server)
                .assertMethodEquals("HEAD")
                .assertPathEquals("/hello/user")
                .assertHeaderEquals("Accept", "text/plain")
                .assertHeaderEquals("accessToken", "11111111")
                .assertHeaderEquals("test", "testquery:dsds")
                .assertHeaderEquals("test2", "testquery2: dsds")
                .assertQueryEquals("username", "foo");
    }

    @Test
    public void testSimpleHead2() {
        server.enqueue(emptyHeadResponse());
        headClient.simpleHead2();
        mockRequest(server)
                .assertMethodEquals("HEAD")
                .assertPathEquals("/hello/user")
                .assertHeaderEquals("Accept", "text/plain")
                .assertHeaderEquals("accessToken", "11111111")
                .assertHeaderEquals("test", "testquery:dsds")
                .assertHeaderEquals("test2", "testquery2: dsds")
                .assertQueryEquals("username", "foo");
    }

    @Test
    public void testSimpleHead3() {
        server.enqueue(emptyHeadResponse());
        headClient.simpleHead3();
        mockRequest(server)
                .assertMethodEquals("HEAD")
                .assertPathEquals("/hello/user")
                .assertHeaderEquals("Accept", "text/plain")
                .assertHeaderEquals("accessToken", "11111111")
                .assertHeaderEquals("test", "testquery:dsds")
                .assertHeaderEquals("test2", "testquery2: dsds")
                .assertQueryEquals("username", "foo");
    }


    @Test
    public void testHeadHelloUser3() {
        server.enqueue(emptyHeadResponse());
        accessTokenLocal.set("11111111");
        Map<String, Object> headers = new HashMap<>();
        headers.put("Accept", "text/plain");
        headers.put("accessToken", accessTokenLocal.get());
        headers.put("test", "testquery:dsds");
        headers.put("test2", "testquery2: dsds");
        headClient.headHelloUser(headers, "foo");
        mockRequest(server)
                .assertMethodEquals("HEAD")
                .assertPathEquals("/hello/user")
                .assertHeaderEquals("Accept", "text/plain")
                .assertHeaderEquals("accessToken", "11111111")
                .assertHeaderEquals("test", "testquery:dsds")
                .assertHeaderEquals("test2", "testquery2: dsds")
                .assertQueryEquals("username", "foo");
    }

    @Test
    public void testHeadHelloUser4() {
        server.enqueue(emptyHeadResponse());
        TestHeaders headers = new TestHeaders();
        headers.setAccept("text/plain");
        headers.setAccessToken("11111111");
        headers.setTest("testquery:dsds");
        headers.setTest2("testquery2: dsds");
        headClient.headHelloUser(headers);
        mockRequest(server)
                .assertMethodEquals("HEAD")
                .assertPathEquals("/hello/user")
                .assertHeaderEquals("Accept", "text/plain")
                .assertHeaderEquals("accessToken", "11111111")
                .assertHeaderEquals("test", "testquery:dsds")
                .assertHeaderEquals("test2", "testquery2: dsds")
                .assertQueryEquals("username", "foo");
    }


   @Test
    public void testResponseHead() {
        server.enqueue(new MockResponse()
                .setHeader("server", "mock server")
                .setHeader("Content-Length", "0"));
        ForestResponse response = headClient.responseHead();
        assertThat(response)
                .isNotNull()
                .extracting(
                        ForestResponse::getStatusCode,
                        ForestResponse::isSuccess,
                        ForestResponse::isError)
                .contains(200, true, false);
        assertThat(response.getHeaderValue("server")).isEqualTo("mock server");
        assertThat(response.getHeaderValue("content-length")).isEqualTo("0");
        mockRequest(server)
                .assertMethodEquals("HEAD")
                .assertPathEquals("/hello/user")
                .assertHeaderEquals("Accept", "text/plain")
                .assertHeaderEquals("accessToken", "11111111")
                .assertHeaderEquals("test", "testquery:dsds")
                .assertHeaderEquals("test2", "testquery2: dsds")
                .assertQueryEquals("username", "foo");
    }

}
