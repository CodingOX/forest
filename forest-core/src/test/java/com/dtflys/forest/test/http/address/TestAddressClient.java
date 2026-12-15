package com.dtflys.forest.test.http.address;

import com.dtflys.forest.annotation.Address;
import com.dtflys.forest.annotation.BaseRequest;
import com.dtflys.forest.annotation.Get;
import com.dtflys.forest.annotation.Var;
import com.dtflys.forest.callback.AddressSource;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.http.ForestAddress;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.test.ForestClientTest;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;

import static com.dtflys.forest.mock.MockServerRequest.mockRequest;
import static org.assertj.core.api.AssertionsForClassTypes.assertThat;

public class TestAddressClient extends ForestClientTest {

    public final static String EXPECTED = "{\"status\": \"ok\"}";

    @Rule
    public MockWebServer server = new MockWebServer();

    private static ForestConfiguration configuration;

    private AddressClient addressClient;

    private AddressClient2 addressClient2;

    @BeforeClass
    public static void prepareClient() {
        configuration = ForestConfiguration.createConfiguration();
    }


    public TestAddressClient(String backend, String jsonConverter) {
        super(backend, jsonConverter, configuration);
        addressClient = configuration.createInstance(AddressClient.class);
        addressClient2 = configuration.createInstance(AddressClient2.class);
    }

    @Test
    public void testAddress_host_port() {
        server.enqueue(new MockResponse().setBody(EXPECTED));
        ForestRequest<String> request = addressClient.testHostPort("localhost", server.getPort());
        assertThat(request.getHost()).isEqualTo("localhost");
        assertThat(request.getPort()).isEqualTo(server.getPort());
        assertThat(request.isSSL()).isFalse();
        String result = request.execute(String.class);
        assertThat(result).isEqualTo(EXPECTED);
    }


    @Test
    public void testAddress_https_host_port() {
        ForestRequest<String> request = addressClient.testHttpsHostPort("127.0.0.1", 333);
        assertThat(request.host()).isEqualTo("127.0.0.1");
        assertThat(request.port()).isEqualTo(333);
        assertThat(request.isSSL()).isTrue();
    }

    @Test
    public void testAddress_source() {
        server.enqueue(new MockResponse().setBody(EXPECTED));
        ForestRequest<String> request = addressClient.testAddressSource(server.getPort());
        assertThat(request.getHost()).isEqualTo("127.0.0.1");
        assertThat(request.getPort()).isEqualTo(server.getPort());
        String result = request.execute(String.class);
        assertThat(result).isEqualTo(EXPECTED);
    }

    @Test
    public void testAddress_basePath() {
        server.enqueue(new MockResponse().setBody(EXPECTED));
        ForestRequest<String> request = addressClient.testBasePath("localhost", server.getPort(), "BASE/1/2");
        String result = request.execute(String.class);
        assertThat(request.host()).isEqualTo("localhost");
        assertThat(request.port()).isEqualTo(server.getPort());
        assertThat(request.basePath()).isEqualTo("/BASE/1/2");
        assertThat(result).isEqualTo(EXPECTED);

        mockRequest(server)
                .assertPathEquals("/BASE/1/2/xxx");
    }

    @Test
    public void testAddress_basePath2() {
        server.enqueue(new MockResponse().setBody(EXPECTED));
        ForestRequest<String> request = addressClient.testBasePath(
                "127.0.0.1", server.getPort(), "http://localhost:" + server.getPort() + "/BASE/1/2");
        String result = request.execute(String.class);
        assertThat(request.host()).isEqualTo("127.0.0.1");
        assertThat(request.port()).isEqualTo(server.getPort());
        assertThat(request.basePath()).isEqualTo("/BASE/1/2");
        assertThat(result).isEqualTo(EXPECTED);

        mockRequest(server)
                .assertPathEquals("/BASE/1/2/xxx");
    }

    @Test
    public void testAddress_basePathOnly() {
        server.enqueue(new MockResponse().setBody(EXPECTED));
        ForestRequest<String> request = addressClient.testBasePathOnly(server.getPort());
        String result = request.execute(String.class);
        assertThat(request.host()).isEqualTo("localhost");
        assertThat(request.port()).isEqualTo(server.getPort());
        assertThat(request.basePath()).isEqualTo("/aaa");
        assertThat(result).isEqualTo(EXPECTED);

        mockRequest(server)
                .assertPathEquals("/aaa/xxx");
    }


    @Test
    public void testAddress_base() {
        server.enqueue(new MockResponse().setBody(EXPECTED));
        ForestRequest<String> request = addressClient2.sendAddressSource(server.getPort());
        assertThat(request.getHost()).isEqualTo("127.0.0.1");
        assertThat(request.getPort()).isEqualTo(server.getPort());
        String result = request.execute(String.class);
        assertThat(result).isEqualTo(EXPECTED);
        mockRequest(server).assertPathEquals("/");
    }

    @Test
    public void testAddress_base2() {
        server.enqueue(new MockResponse().setBody(EXPECTED));
        ForestRequest<String> request = addressClient2.sendAddressSource2(server.getPort());
        request.addQuery("a", 123);
        assertThat(request.getQueryString()).isNotBlank();
        assertThat(request.getBasePath()).isEqualTo("/base/path");
        assertThat(request.getHost()).isEqualTo("localhost");
        assertThat(request.getPort()).isEqualTo(server.getPort());
        String result = request.execute(String.class);
        assertThat(result).isEqualTo(EXPECTED);
        mockRequest(server).assertPathEquals("/base/path/");
    }

    public interface PlainPathClient {
        @Get("/plain")
        ForestRequest<String> call();
    }

    @BaseRequest(baseURL = "http://localhost")
    public interface BaseUrlOverrideClient {
        @Get("/override")
        ForestRequest<String> call();
    }

    @Test
    public void testGlobalBaseAddressYieldsToBaseRequestUrl() {
        // #11：全局 baseAddress 作为默认兜底地址生效，但不得覆盖接口级 @BaseRequest(baseURL)
        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        conf.setBackend(this.backend);
        conf.setBaseAddressScheme("https");
        conf.setBaseAddressHost("127.0.0.1");
        conf.setBaseAddressPort(8443);

        PlainPathClient plainClient = conf.createInstance(PlainPathClient.class);
        ForestRequest<String> plainReq = plainClient.call();
        assertThat(plainReq.getScheme()).isEqualTo("https");
        assertThat(plainReq.getHost()).isEqualTo("127.0.0.1");
        assertThat(plainReq.getPort()).isEqualTo(8443);

        BaseUrlOverrideClient overrideClient = conf.createInstance(BaseUrlOverrideClient.class);
        ForestRequest<String> overrideReq = overrideClient.call();
        assertThat(overrideReq.getScheme()).isEqualTo("http");
        assertThat(overrideReq.getHost()).isEqualTo("localhost");
    }

    public static class GlobalTestAddressSource implements AddressSource {
        @Override
        public ForestAddress getAddress(ForestRequest req) {
            return new ForestAddress("https", "127.0.0.1", 9443);
        }
    }

    @Test
    public void testGlobalBaseAddressSourceYieldsToBaseRequestUrl() {
        // #11：全局 baseAddressSource 同样作为默认兜底生效，不压过接口级 @BaseRequest(baseURL)
        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        conf.setBackend(this.backend);
        conf.setBaseAddressSourceClass(GlobalTestAddressSource.class);

        PlainPathClient plainClient = conf.createInstance(PlainPathClient.class);
        ForestRequest<String> plainReq = plainClient.call();
        assertThat(plainReq.getScheme()).isEqualTo("https");
        assertThat(plainReq.getHost()).isEqualTo("127.0.0.1");
        assertThat(plainReq.getPort()).isEqualTo(9443);

        BaseUrlOverrideClient overrideClient = conf.createInstance(BaseUrlOverrideClient.class);
        ForestRequest<String> overrideReq = overrideClient.call();
        assertThat(overrideReq.getScheme()).isEqualTo("http");
        assertThat(overrideReq.getHost()).isEqualTo("localhost");
    }

    @BaseRequest(baseURL = "http://localhost")
    @Address(host = "127.0.0.1", port = "8081")
    public interface BaseUrlAndInterfaceAddressClient {
        @Get("/inherit")
        ForestRequest<String> inheritBaseUrl();

        @Get("/method-override")
        @Address(host = "127.0.0.2", port = "8082")
        ForestRequest<String> methodAddressOverride();

        @Get("http://example.com/full")
        ForestRequest<String> fullUrlWithoutPort();
    }

    @Test
    public void testAddressPrecedenceHierarchy() {
        // #11：验证完整优先级：方法级 @Address > 接口级 @BaseRequest(baseURL) > 接口级 @Address > 全局 baseAddress
        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        conf.setBackend(this.backend);
        conf.setBaseAddressScheme("https");
        conf.setBaseAddressHost("127.0.0.9");
        conf.setBaseAddressPort(8443);

        BaseUrlAndInterfaceAddressClient client = conf.createInstance(BaseUrlAndInterfaceAddressClient.class);
        ForestRequest<String> baseUrlReq = client.inheritBaseUrl();
        assertThat(baseUrlReq.getScheme()).isEqualTo("http");
        assertThat(baseUrlReq.getHost()).isEqualTo("localhost");

        ForestRequest<String> methodReq = client.methodAddressOverride();
        assertThat(methodReq.getHost()).isEqualTo("127.0.0.2");
        assertThat(methodReq.getPort()).isEqualTo(8082);

        // 完整 URL 未显式声明端口时，应保持协议默认端口 80，不被接口 @Address 或全局 baseAddress 的端口污染
        ForestRequest<String> fullUrlReq = client.fullUrlWithoutPort();
        assertThat(fullUrlReq.getHost()).isEqualTo("example.com");
        assertThat(fullUrlReq.getPort()).isEqualTo(80);
    }

    @Address(basePath = "http://user:pass@localhost:{port}/aaa")
    public interface InterfaceBasePathAndUserInfoClient {
        @Get("/sub")
        ForestRequest<String> relative();

        @Get("/sub")
        @Address(basePath = "/override")
        ForestRequest<String> methodOverride();

        @Get("http://example.com/full")
        ForestRequest<String> fullUrl();
    }

    @BaseRequest(baseURL = "http://localhost/v1")
    @Address(basePath = "http://127.0.0.1:8081/legacy")
    public interface BaseUrlOverridesInterfaceBasePathClient {
        @Get("/inherit")
        ForestRequest<String> inheritBaseUrl();
    }

    public interface DynamicUrlAddressUserInfoClient {
        @Get("http://secret:pwd@other.example.com/{path}")
        @Address(host = "localhost", port = "{port}")
        ForestRequest<String> overriddenHostDropsTemplateUserInfo(@Var("path") String path, @Var("port") int port);

        @Get("http://secret:pwd@other.example.com/{path}")
        @Address(host = "localhost", port = "{port}", basePath = "http://addrUser:addrPass@localhost:{port}/v2")
        ForestRequest<String> addressUserInfoTakesPrecedence(@Var("path") String path, @Var("port") int port);
    }

    @Test
    public void testInterfaceAddressBasePathAndUserInfoAndFullUrlOverride() {
        server.enqueue(new MockResponse().setBody(EXPECTED));
        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        conf.setBackend(this.backend);
        conf.setVariableValue("port", server.getPort());

        InterfaceBasePathAndUserInfoClient client = conf.createInstance(InterfaceBasePathAndUserInfoClient.class);
        ForestRequest<String> relReq = client.relative();
        assertThat(relReq.basePath()).isEqualTo("/aaa");
        assertThat(relReq.getUserInfo()).isEqualTo("user:pass");
        assertThat(relReq.executeAsString()).isEqualTo(EXPECTED);
        mockRequest(server).assertPathEquals("/aaa/sub");

        ForestRequest<String> overrideReq = client.methodOverride();
        assertThat(overrideReq.basePath()).isEqualTo("/override");

        // 完整 URL 不应继承接口 @Address(basePath=...) 的路径前缀、用户信息或端口
        ForestRequest<String> fullReq = client.fullUrl();
        assertThat(fullReq.getHost()).isEqualTo("example.com");
        assertThat(fullReq.getPort()).isEqualTo(80);
        assertThat(fullReq.basePath()).isNull();
        assertThat(fullReq.getUserInfo()).isNull();
        assertThat(fullReq.urlString()).isEqualTo("http://example.com/full");

        // @BaseRequest(baseURL) 优先级高于接口 @Address 时，接口 @Address 的 basePath 不应混入
        BaseUrlOverridesInterfaceBasePathClient baseUrlClient =
                conf.createInstance(BaseUrlOverridesInterfaceBasePathClient.class);
        ForestRequest<String> inheritReq = baseUrlClient.inheritBaseUrl();
        assertThat(inheritReq.getHost()).isEqualTo("localhost");
        assertThat(inheritReq.basePath()).isNull();
        assertThat(inheritReq.urlString()).isEqualTo("http://localhost/v1/inherit");

        // DynamicURL 方法级 @Address 覆盖 host 时，userInfo 必须跟随 @Address 来源，不得将模板旧主机的凭据泄露给新主机
        DynamicUrlAddressUserInfoClient dynClient = conf.createInstance(DynamicUrlAddressUserInfoClient.class);
        ForestRequest<String> dropCredReq = dynClient.overriddenHostDropsTemplateUserInfo("ping", server.getPort());
        assertThat(dropCredReq.getHost()).isEqualTo("localhost");
        assertThat(dropCredReq.getUserInfo()).isNull();

        ForestRequest<String> addrCredReq = dynClient.addressUserInfoTakesPrecedence("ping", server.getPort());
        assertThat(addrCredReq.getHost()).isEqualTo("localhost");
        assertThat(addrCredReq.getUserInfo()).isEqualTo("addrUser:addrPass");
    }


}
