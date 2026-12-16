package com.dtflys.forest.test;

import com.dtflys.forest.Forest;
import com.dtflys.forest.annotation.Address;
import com.dtflys.forest.annotation.Body;
import com.dtflys.forest.annotation.Get;
import com.dtflys.forest.annotation.JSONBody;
import com.dtflys.forest.annotation.Post;
import com.dtflys.forest.annotation.Var;
import com.dtflys.forest.callback.AddressSource;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.converter.ConvertOptions;
import com.dtflys.forest.filter.Filter;
import com.dtflys.forest.http.ForestAddress;
import com.dtflys.forest.http.ForestDynamicURL;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestURL;
import com.dtflys.forest.http.body.NameValueRequestBody;
import com.dtflys.forest.mapping.MappingURLTemplate;
import com.dtflys.forest.reflection.ConstantVariable;
import com.dtflys.forest.utils.ForestDataType;
import okhttp3.HttpUrl;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.Rule;
import org.junit.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #33 回归测试：
 * 1. URL 模板尾部 '&' 被 split("&") 吞掉问题及动态 query 键/值边界（含空串、含 '=' / '&'、多空段）；
 * 2. @Address / ForestURL / ForestDynamicURL 端口覆盖、强制切换重置、延迟求值与 #11 回归保护；
 * 3. @JSONBody String / @Body String / 具名 @JSONBody / Map / Filter 参数按字面量透传，不误作模板求值，
 *    同时保持 @Post(data=...) 与编程式 addBody(String) 模板渲染能力。
 */
public class TestIssue33UrlAddressAndJsonBodyFixes {

    @Rule
    public MockWebServer server = new MockWebServer();

    public static class DynamicPortAddressSource implements AddressSource {
        @Override
        public ForestAddress getAddress(ForestRequest req) {
            int port = (Integer) req.getVariableValue("port");
            return new ForestAddress("127.0.0.1", port);
        }
    }

    public static class WrapBracesFilter implements Filter {
        @Override
        public Object doFilter(ForestConfiguration configuration, Object data) {
            return "{\"f\":\"${undefined_var}\",\"raw\":\"" + data + "\"}";
        }
    }

    public interface UrlQueryClient {
        @Get("http://127.0.0.1:{port}/jsonp?callback=JLM_JP_999&{parameters}")
        String jsonpBrace(@Var("port") int port, @Var("parameters") String parameters);

        @Get("http://127.0.0.1:{port}/jsonp?callback=JLM_JP_999&${parameters}")
        String jsonpDollar(@Var("port") int port, @Var("parameters") String parameters);

        @Get("http://127.0.0.1:{port}/test?{p1}&{p2}")
        String twoFragments(@Var("port") int port, @Var("p1") String p1, @Var("p2") String p2);

        @Get("http://127.0.0.1:{port}/test?a=1&{k}={v}")
        String dynamicKeyVal(@Var("port") int port, @Var("k") String k, @Var("v") String v);

        @Get("http://127.0.0.1:{port}/test?pre_{k}={v}")
        String prefixDynamicKey(@Var("port") int port, @Var("k") String k, @Var("v") String v);

        @Get("http://127.0.0.1:{port}/test?{k}_suf={v}")
        String suffixDynamicKey(@Var("port") int port, @Var("k") String k, @Var("v") String v);

        @Get("http://127.0.0.1:{port}/test?a={a}=y")
        String valueWithEquals(@Var("port") int port, @Var("a") String a);

        @Get("http://127.0.0.1:{port}/test?a={a}&b={b}")
        String twoValues(@Var("port") int port, @Var("a") String a, @Var("b") String b);

        @Get("http://127.0.0.1:{port}/test?a=1&{opt}")
        String optionalTrailing(@Var("port") int port, @Var("opt") String opt);

        @Get("http://127.0.0.1:{port}/test?a=1&&b=2&")
        String consecutiveAndTrailingAmp(@Var("port") int port);
    }

    public interface AddressOverrideClient {
        @Get("http://other.example.com/{path}")
        @Address(host = "127.0.0.1", port = "{port}")
        String overrideWithStaticAddress(@Var("port") int port, @Var("path") String path);

        @Get("http://other.example.com/{path}")
        @Address(source = DynamicPortAddressSource.class)
        String overrideWithAddressSource(@Var("port") int port, @Var("path") String path);

        @Get("http://old.example.com:8080/{path}")
        @Address(scheme = "https", host = "new.example.com")
        ForestRequest<String> buildHttpsNewHostFromDynamic8080(@Var("path") String path);

        @Get("http://old.example.com:8080/{path}")
        @Address(scheme = "https")
        ForestRequest<String> buildHttpsOnlyFromDynamic8080(@Var("path") String path);
    }

    public interface BaseAddressClient {
        @Get("/{path}")
        @Address(scheme = "https", host = "override.example.com")
        ForestRequest<String> buildOverriddenRelative(@Var("path") String path);

        @Get("{fullUrl}")
        String callFullDynamicUrl(@Var("fullUrl") String fullUrl);
    }

    @Address(scheme = "http", host = "base.example.com", port = "8080", basePath = "/base")
    public interface FullUrlWithInterfaceBaseAddressClient {
        @Get("{fullUrl}")
        String callFullDynamicUrl(@Var("fullUrl") String fullUrl);
    }

    public interface JsonAndRawBodyClient {
        @Post("http://127.0.0.1:{port}/json-str")
        String postJsonString(@Var("port") int port, @JSONBody String rawJson);

        @Post("http://127.0.0.1:{port}/body-str")
        String postBodyString(@Var("port") int port, @Body String rawBody);

        @Post("http://127.0.0.1:{port}/json-named")
        String postNamedJsonString(@Var("port") int port, @JSONBody("msg") String msg);

        @Post("http://127.0.0.1:{port}/json-map")
        String postJsonMap(@Var("port") int port, @JSONBody Map<String, Object> payload);

        @Post("http://127.0.0.1:{port}/json-filter")
        String postFilteredJson(@Var("port") int port, @JSONBody(filter = "wrapBraces") String val);

        @Post(url = "http://127.0.0.1:{port}/data-json", contentType = "application/json", data = "{\"k\":\"${v}\"}")
        String postDataJsonTemplate(@Var("port") int port, @Var("v") String v);

        @Post(url = "http://127.0.0.1:{port}/data-form", data = "k=${v!}")
        String postDataFormTemplate(@Var("port") int port, @Var("v") String v);
    }

    @Test
    public void testUrlTemplateTrailingAmpersandAndQueryEdgeCases() throws Exception {
        ForestConfiguration cfg = ForestConfiguration.createConfiguration();
        UrlQueryClient client = cfg.createInstance(UrlQueryClient.class);
        int port = server.getPort();

        // 1) 尾部 & + {parameters} / ${parameters}
        server.enqueue(new MockResponse().setBody("ok"));
        client.jsonpBrace(port, "foo=1&bar=2");
        RecordedRequest r1 = server.takeRequest(5, TimeUnit.SECONDS);
        HttpUrl u1 = r1.getRequestUrl();
        assertThat(u1.queryParameter("callback")).isEqualTo("JLM_JP_999");
        assertThat(u1.queryParameter("foo")).isEqualTo("1");
        assertThat(u1.queryParameter("bar")).isEqualTo("2");

        server.enqueue(new MockResponse().setBody("ok"));
        client.jsonpDollar(port, "foo=1&bar=2");
        RecordedRequest r2 = server.takeRequest(5, TimeUnit.SECONDS);
        HttpUrl u2 = r2.getRequestUrl();
        assertThat(u2.queryParameter("callback")).isEqualTo("JLM_JP_999");
        assertThat(u2.queryParameter("foo")).isEqualTo("1");
        assertThat(u2.queryParameter("bar")).isEqualTo("2");

        // 2) ?{p1}&{p2}
        server.enqueue(new MockResponse().setBody("ok"));
        client.twoFragments(port, "x=1", "y=2");
        RecordedRequest r3 = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(r3.getRequestUrl().queryParameter("x")).isEqualTo("1");
        assertThat(r3.getRequestUrl().queryParameter("y")).isEqualTo("2");

        // 3) 动态参数名：?a=1&{k}={v}、?pre_{k}={v}、?{k}_suf={v}
        server.enqueue(new MockResponse().setBody("ok"));
        client.dynamicKeyVal(port, "foo", "bar");
        RecordedRequest r4 = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(r4.getRequestUrl().queryParameter("a")).isEqualTo("1");
        assertThat(r4.getRequestUrl().queryParameter("foo")).isEqualTo("bar");

        server.enqueue(new MockResponse().setBody("ok"));
        client.prefixDynamicKey(port, "foo", "bar");
        RecordedRequest r5 = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(r5.getRequestUrl().queryParameter("pre_foo")).isEqualTo("bar");

        server.enqueue(new MockResponse().setBody("ok"));
        client.suffixDynamicKey(port, "foo", "bar");
        RecordedRequest r6 = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(r6.getRequestUrl().queryParameter("foo_suf")).isEqualTo("bar");

        // 4) 值内含 '='：?a={a}=y -> a = "x=y"
        server.enqueue(new MockResponse().setBody("ok"));
        client.valueWithEquals(port, "x");
        RecordedRequest r7 = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(r7.getRequestUrl().queryParameter("a")).isEqualTo("x=y");

        // 5) 值内含 '&' 与空值：?a={a}&b={b}
        server.enqueue(new MockResponse().setBody("ok"));
        client.twoValues(port, "x&y", "");
        RecordedRequest r8 = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(r8.getRequestUrl().queryParameter("a")).isEqualTo("x&y");
        assertThat(r8.getRequestUrl().queryParameter("b")).isEqualTo("");

        // 6) 尾部可选片段为空串：不抛 StringIndexOutOfBoundsException，不插入空参数
        server.enqueue(new MockResponse().setBody("ok"));
        client.optionalTrailing(port, "");
        RecordedRequest r9 = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(r9.getRequestUrl().queryParameterNames()).containsExactly("a");
        assertThat(r9.getRequestUrl().queryParameter("a")).isEqualTo("1");

        // 7) 连续 && 与末尾孤立 & 不插入空键参数
        server.enqueue(new MockResponse().setBody("ok"));
        client.consecutiveAndTrailingAmp(port);
        RecordedRequest r11 = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(r11.getRequestUrl().queryParameterNames()).containsExactly("a", "b");
        assertThat(r11.getRequestUrl().queryParameter("a")).isEqualTo("1");
        assertThat(r11.getRequestUrl().queryParameter("b")).isEqualTo("2");
    }

    @Test
    public void testAddressAndPortOverridesAcrossStaticAndDynamicUrls() throws Exception {
        // 1) 静态 ForestURL：forced setAddress 切换 scheme/host 且未指定端口时重置旧端口 8080 -> 443
        ForestURL staticUrl = ForestURL.create("http://old.example.com:8080/api/v1");
        assertThat(staticUrl.getPort()).isEqualTo(8080);
        staticUrl.setAddress(new ForestAddress("https", "new.example.com", -1), true);
        assertThat(staticUrl.getScheme()).isEqualTo("https");
        assertThat(staticUrl.getHost()).isEqualTo("new.example.com");
        assertThat(staticUrl.getPort()).isEqualTo(443);

        // 2) 非强制 setAddress 设置 https + host + port=-1，先调用 getPort()（早于 getScheme()）必须返回 443
        ForestURL lazySslUrl = ForestURL.parse("/relative");
        lazySslUrl.setBaseAddress(new ForestAddress("http", "base.example.com", 8080, "/base"));
        lazySslUrl.setAddress(new ForestAddress("https", "override.example.com", -1), false);
        assertThat(lazySslUrl.getPort()).isEqualTo(443);
        assertThat(lazySslUrl.getScheme()).isEqualTo("https");
        assertThat(lazySslUrl.getHost()).isEqualTo("override.example.com");
        assertThat(lazySslUrl.toURLString()).isEqualTo("https://override.example.com/relative");

        // 3) #11 回归保护：单独 url.setScheme("https")（未覆盖 host）保留 baseAddress 端口 8080
        ForestURL schemeOnlyUrl = ForestURL.parse("/keep-port");
        schemeOnlyUrl.setBaseAddress(new ForestAddress("http", "127.0.0.1", 8080));
        schemeOnlyUrl.setScheme("https");
        assertThat(schemeOnlyUrl.getScheme()).isEqualTo("https");
        assertThat(schemeOnlyUrl.getPort()).isEqualTo(8080);

        // 4) basePath-only setAddress 保留原端口 8080
        ForestURL basePathOnlyUrl = ForestURL.create("http://127.0.0.1:8080/items");
        basePathOnlyUrl.setAddress(new ForestAddress(null, null, -1, "/v2"), false);
        assertThat(basePathOnlyUrl.getPort()).isEqualTo(8080);

        // 5) 动态 URL + forced setAddress 重置端口
        ForestConfiguration cfg = ForestConfiguration.createConfiguration();
        ForestRequest<?> dynReq = cfg.get("http://old.example.com:8080/{path}").setVariable("path", "demo");
        ForestURL dynUrl = dynReq.url();
        assertThat(dynUrl).isInstanceOf(ForestDynamicURL.class);
        assertThat(dynUrl.getPort()).isEqualTo(8080);
        dynUrl.setAddress(new ForestAddress("https", "new.example.com", -1), true);
        assertThat(dynUrl.getPort()).isEqualTo(443);
        assertThat(dynUrl.getScheme()).isEqualTo("https");
        assertThat(dynUrl.getHost()).isEqualTo("new.example.com");

        // 6) 声明式 @Address 覆盖动态 URL 的 scheme/host 与相对 URL 的接口级 baseAddress
        AddressOverrideClient addrClient = cfg.createInstance(AddressOverrideClient.class);
        ForestRequest<String> rHttpsNewHost = addrClient.buildHttpsNewHostFromDynamic8080("hello");
        assertThat(rHttpsNewHost.url().getScheme()).isEqualTo("https");
        assertThat(rHttpsNewHost.url().getHost()).isEqualTo("new.example.com");
        assertThat(rHttpsNewHost.url().getPort()).isEqualTo(443);

        ForestRequest<String> rHttpsOnly = addrClient.buildHttpsOnlyFromDynamic8080("hello");
        assertThat(rHttpsOnly.url().getScheme()).isEqualTo("https");
        assertThat(rHttpsOnly.url().getHost()).isEqualTo("old.example.com");
        assertThat(rHttpsOnly.url().getPort()).isEqualTo(443);

        ForestConfiguration baseAddrCfg = ForestConfiguration.createConfiguration();
        baseAddrCfg.setBaseAddress(new ForestAddress("http", "base.example.com", 8080, "/base"));
        BaseAddressClient baseClient = baseAddrCfg.createInstance(BaseAddressClient.class);
        ForestRequest<String> rRelOverride = baseClient.buildOverriddenRelative("item");
        assertThat(rRelOverride.url().getScheme()).isEqualTo("https");
        assertThat(rRelOverride.url().getHost()).isEqualTo("override.example.com");
        assertThat(rRelOverride.url().getPort()).isEqualTo(443);
        assertThat(rRelOverride.url().toURLString()).isEqualTo("https://override.example.com/item");

        // 7) 双后端真实 MockWebServer 验证：@Address(host, port) / @Address(source) 覆盖动态 URL，及 #11 完整动态 URL 忽略接口 baseAddress 端口
        for (String backend : Arrays.asList("okhttp3", "httpclient")) {
            ForestConfiguration bCfg = ForestConfiguration.createConfiguration();
            bCfg.setBackendName(backend);
            AddressOverrideClient bAddrClient = bCfg.createInstance(AddressOverrideClient.class);
            FullUrlWithInterfaceBaseAddressClient bBaseClient = bCfg.createInstance(FullUrlWithInterfaceBaseAddressClient.class);

            server.enqueue(new MockResponse().setBody("hit-static-addr"));
            assertThat(bAddrClient.overrideWithStaticAddress(server.getPort(), "p1")).isEqualTo("hit-static-addr");
            RecordedRequest rec1 = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(rec1.getPath()).isEqualTo("/p1");

            server.enqueue(new MockResponse().setBody("hit-source-addr"));
            assertThat(bAddrClient.overrideWithAddressSource(server.getPort(), "p2")).isEqualTo("hit-source-addr");
            RecordedRequest rec2 = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(rec2.getPath()).isEqualTo("/p2");

            server.enqueue(new MockResponse().setBody("hit-full-dyn"));
            String fullUrl = "http://127.0.0.1:" + server.getPort() + "/full-dyn";
            assertThat(bBaseClient.callFullDynamicUrl(fullUrl)).isEqualTo("hit-full-dyn");
            RecordedRequest rec3 = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(rec3.getPath()).isEqualTo("/full-dyn");
        }
    }

    @Test
    public void testJsonBodyAndBodyStringsSentVerbatimWhileTemplatesStillWork() throws Exception {
        // 1) NameValueRequestBody.getValue() 与 ConvertOptions.getValue(val, null) 正确解包 ConstantVariable
        ConstantVariable cv = new ConstantVariable("{\"x\":\"${not_a_var}\"}");
        NameValueRequestBody nvBody = new NameValueRequestBody("msg", cv);
        assertThat(nvBody.getValue()).isEqualTo("{\"x\":\"${not_a_var}\"}");
        assertThat(ConvertOptions.defaultOptions().getValue(cv, null)).isEqualTo("{\"x\":\"${not_a_var}\"}");

        String[] rawPayloads = new String[]{
                "{}",
                "{\"a\":{}}",
                "{\"tpl\":\"${undefined_var}\"}",
                "{\"prop\":\"#{os.name}\"}",
                "{\"broken\":\"{123\"}"
        };

        for (String backend : Arrays.asList("okhttp3", "httpclient")) {
            ForestConfiguration cfg = ForestConfiguration.createConfiguration();
            cfg.setBackendName(backend);
            cfg.registerFilter("wrapBraces", WrapBracesFilter.class);
            JsonAndRawBodyClient client = cfg.createInstance(JsonAndRawBodyClient.class);
            int port = server.getPort();

            // 2) @JSONBody String 与 @Body String 原样透传，不误按模板解析
            for (String payload : rawPayloads) {
                server.enqueue(new MockResponse().setBody("ok"));
                assertThat(client.postJsonString(port, payload)).isEqualTo("ok");
                RecordedRequest recJson = server.takeRequest(5, TimeUnit.SECONDS);
                assertThat(recJson.getBody().readUtf8()).isEqualTo(payload);

                server.enqueue(new MockResponse().setBody("ok"));
                assertThat(client.postBodyString(port, payload)).isEqualTo("ok");
                RecordedRequest recBody = server.takeRequest(5, TimeUnit.SECONDS);
                assertThat(recBody.getBody().readUtf8()).isEqualTo(payload);
            }

            // 3) 具名 @JSONBody("msg") String
            server.enqueue(new MockResponse().setBody("ok"));
            client.postNamedJsonString(port, "${undefined_var}/{123");
            RecordedRequest recNamed = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(recNamed.getBody().readUtf8()).contains("\"${undefined_var}/{123\"");

            // 4) @JSONBody Map 含未定义模板表达式与非法大括号
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("tpl", "${undefined_var}");
            map.put("broken", "{123");
            server.enqueue(new MockResponse().setBody("ok"));
            client.postJsonMap(port, map);
            RecordedRequest recMap = server.takeRequest(5, TimeUnit.SECONDS);
            String mapBody = recMap.getBody().readUtf8();
            assertThat(mapBody).contains("\"${undefined_var}\"").contains("\"{123\"");

            // 5) @JSONBody(filter = "wrapBraces") 输出含模板语法也不二次求值
            server.enqueue(new MockResponse().setBody("ok"));
            client.postFilteredJson(port, "val");
            RecordedRequest recFilter = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(recFilter.getBody().readUtf8()).isEqualTo("{\"f\":\"${undefined_var}\",\"raw\":\"val\"}");

            // 6) 保留 @Post(data = ...) JSON/Form 模板渲染能力，且变量值含 ${literal} 时不二次求值
            server.enqueue(new MockResponse().setBody("ok"));
            client.postDataJsonTemplate(port, "hello-json");
            RecordedRequest recDataJson = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(recDataJson.getBody().readUtf8()).isEqualTo("{\"k\":\"hello-json\"}");

            server.enqueue(new MockResponse().setBody("ok"));
            client.postDataFormTemplate(port, "${literal}");
            RecordedRequest recDataForm = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(recDataForm.getBody().readUtf8()).isEqualTo("k=%24%7Bliteral%7D");

            // 7) 保留编程式 ForestRequest.addBody(String) JSON 模板渲染能力
            server.enqueue(new MockResponse().setBody("ok"));
            cfg.post("http://127.0.0.1:" + port + "/prog-tpl")
                    .contentTypeJson()
                    .setVariable("v", "world")
                    .addBody("{\"msg\":\"hello {v}\"}")
                    .executeAsString();
            RecordedRequest recProg = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(recProg.getBody().readUtf8()).isEqualTo("{\"msg\":\"hello world\"}");
        }
    }
}
