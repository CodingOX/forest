package com.dtflys.forest.test;

import com.dtflys.forest.backend.ContentType;
import com.dtflys.forest.backend.body.AbstractBodyBuilder;
import com.dtflys.forest.backend.httpclient.body.HttpclientBodyBuilder;
import com.dtflys.forest.backend.okhttp3.body.OkHttp3BodyBuilder;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.converter.auto.AutoConverterSourceInputStream;
import com.dtflys.forest.converter.auto.DefaultAutoConverter;
import com.dtflys.forest.converter.json.ForestFastjson2Converter;
import com.dtflys.forest.converter.json.ForestFastjsonConverter;
import com.dtflys.forest.converter.json.ForestGsonConverter;
import com.dtflys.forest.converter.json.ForestJacksonConverter;
import com.dtflys.forest.converter.json.ForestJsonConverter;
import com.dtflys.forest.exceptions.ForestConvertException;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.http.UnclosedResponse;
import com.dtflys.forest.utils.ForestDataType;
import okhttp3.Request;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.apache.http.client.methods.HttpPost;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #31 回归测试：
 * 1. application/stream+json（含大写与 charset 参数）不再误判为二进制流且正常关闭连接；SSE 与 octet-stream 保持流语义
 * 2. 空 Content-Type 零 "null" 崩溃、非法 charset 安全回退、自定义 Content-Type 参数双后端完整保留、显式 setBody 优先级
 * 3. DefaultAutoConverter 对 Object.class 在 4 种 JSON 转换器下正确解析 JSON 且防御 Gson 宽松 "[INFO]"、成对 InputStream 重载与关闭归属
 * 4. AutoConverterSourceInputStream 无死循环、无符号首字节、数组 read 与 close 委派
 */
@RunWith(Parameterized.class)
public class TestIssue31ContentTypeAndAutoConverterFixes {

    private MockWebServer server;
    private ForestConfiguration configuration;
    private final String backendName;

    public TestIssue31ContentTypeAndAutoConverterFixes(String backendName) {
        this.backendName = backendName;
    }

    @Parameterized.Parameters(name = "backend={0}")
    public static List<Object[]> backends() {
        return Arrays.asList(new Object[][]{
                {"okhttp3"},
                {"httpclient"}
        });
    }

    @Before
    public void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
        configuration = ForestConfiguration.createConfiguration();
        configuration.setBackendName(backendName);
        configuration.setCacheEnabled(false);
        configuration.setMaxRetryCount(0);
        configuration.setConnectTimeout(3000);
        configuration.setReadTimeout(3000);
    }

    @After
    public void tearDown() throws IOException {
        if (server != null) {
            server.shutdown();
        }
    }

    public static class StreamPayload {
        private String message;
        private int count;

        public String getMessage() {
            return message;
        }

        public void setMessage(String message) {
            this.message = message;
        }

        public int getCount() {
            return count;
        }

        public void setCount(int count) {
            this.count = count;
        }
    }

    @Test
    public void testApplicationStreamJsonDeserializationAndStreamClassification() throws Exception {
        // 1) ContentType 分类不变式
        ContentType streamJson = new ContentType("application/stream+json; charset=UTF-8", StandardCharsets.UTF_8);
        assertThat(streamJson.isJson()).isTrue();
        assertThat(streamJson.isStream()).isFalse();
        assertThat(streamJson.isBinary()).isFalse();
        assertThat(streamJson.canReadAsBinaryStream()).isFalse();
        assertThat(streamJson.canReadAsString()).isTrue();

        ContentType upperStreamJson = new ContentType("APPLICATION/STREAM+JSON", StandardCharsets.UTF_8);
        assertThat(upperStreamJson.isJson()).isTrue();
        assertThat(upperStreamJson.isStream()).isFalse();

        ContentType streamXml = new ContentType("application/stream+xml", StandardCharsets.UTF_8);
        assertThat(streamXml.isXml()).isTrue();
        assertThat(streamXml.isStream()).isFalse();

        // SSE 与 octet-stream 必须保持 isStream() == true
        ContentType sse = new ContentType("text/event-stream; charset=UTF-8", StandardCharsets.UTF_8);
        assertThat(sse.isStream()).isTrue();
        assertThat(sse.isText()).isTrue();

        ContentType octet = new ContentType("application/octet-stream", StandardCharsets.UTF_8);
        assertThat(octet.isStream()).isTrue();
        assertThat(octet.isBinary()).isTrue();
        assertThat(octet.canReadAsBinaryStream()).isTrue();

        // 空 ContentType 绝不拼出 4 字符 "null"
        ContentType nullCt = new ContentType((String) null, StandardCharsets.UTF_8);
        assertThat(nullCt.isEmpty()).isTrue();
        assertThat(nullCt.toString()).isEmpty();
        assertThat(nullCt.toStringWithoutParameters()).isEmpty();

        // 非法 charset 保留 hasDefinedCharset 标记但安全回退 UTF-8（getCharsetName 不返回非法名称）
        ContentType badCharset = new ContentType("application/json; charset=INVALID_CS_XYZ", StandardCharsets.UTF_8);
        assertThat(badCharset.isHasDefinedCharset()).isTrue();
        assertThat(badCharset.getRawCharset()).isEqualTo("INVALID_CS_XYZ");
        assertThat(badCharset.getCharset()).isEqualTo(StandardCharsets.UTF_8);
        assertThat(badCharset.getCharsetName()).isEqualTo("UTF-8");

        // 2) 双后端端到端反序列化 application/stream+json 为 DTO 与 String，且自动关闭响应不泄漏连接
        server.enqueue(new MockResponse()
                .addHeader("Content-Type", "application/stream+json; charset=UTF-8")
                .setBody("{\"message\":\"webflux-ok\",\"count\":7}"));
        StreamPayload dto = configuration.get("http://127.0.0.1:" + server.getPort() + "/stream-dto")
                .execute(StreamPayload.class);
        assertThat(dto).isNotNull();
        assertThat(dto.getMessage()).isEqualTo("webflux-ok");
        assertThat(dto.getCount()).isEqualTo(7);

        server.enqueue(new MockResponse()
                .addHeader("Content-Type", "APPLICATION/STREAM+JSON")
                .setBody("{\"message\":\"raw-ok\",\"count\":1}"));
        ForestResponse<?> resp = configuration.get("http://127.0.0.1:" + server.getPort() + "/stream-str")
                .executeAsResponse();
        assertThat(resp.getContent()).isEqualTo("{\"message\":\"raw-ok\",\"count\":1}");
        assertThat(resp.isClosed()).isTrue();

        // 3) 持续流契约：声明 UnclosedResponse 接收 application/stream+json 时不提前关闭
        server.enqueue(new MockResponse()
                .addHeader("Content-Type", "application/stream+json")
                .setBody("{\"message\":\"chunk1\"}\n"));
        UnclosedResponse<?> unclosed = configuration.get("http://127.0.0.1:" + server.getPort() + "/stream-unclosed")
                .execute(UnclosedResponse.class);
        try {
            assertThat(unclosed.isClosed()).isFalse();
            assertThat(unclosed.readAsString()).contains("chunk1");
        } finally {
            unclosed.close();
        }
        assertThat(unclosed.isClosed()).isTrue();
    }

    @Test
    public void testCustomContentTypeParametersAndExplicitSetBodyPriority() throws Exception {
        // 1) application/json;domain-name=myDomain（无 charset）双后端保留完整自定义参数
        server.enqueue(new MockResponse().setBody("ok"));
        configuration.post("http://127.0.0.1:" + server.getPort() + "/ct1")
                .contentType("application/json;domain-name=myDomain")
                .addBody("{\"a\":1}")
                .executeAsString();
        RecordedRequest req1 = server.takeRequest();
        assertThat(req1.getHeader("Content-Type")).isEqualTo("application/json;domain-name=myDomain");

        // 2) application/json; charset=UTF-8; domain-name=myDomain（charset 后跟自定义参数）不抛 IllegalCharsetNameException
        server.enqueue(new MockResponse().setBody("ok"));
        ForestRequest<?> r2 = configuration.post("http://127.0.0.1:" + server.getPort() + "/ct2")
                .contentType("application/json; charset=UTF-8; domain-name=myDomain")
                .addBody("{\"b\":2}");
        assertThat(r2.mineContentType().getCharset()).isEqualTo(StandardCharsets.UTF_8);
        assertThat(r2.executeAsString()).isEqualTo("ok");
        RecordedRequest req2 = server.takeRequest();
        assertThat(req2.getHeader("Content-Type")).contains("domain-name=myDomain").contains("charset=UTF-8");

        // 3) 大小写混合与引号包裹的 CHARSET="GBK" + 自定义参数
        server.enqueue(new MockResponse().setBody("ok"));
        ForestRequest<?> r3 = configuration.post("http://127.0.0.1:" + server.getPort() + "/ct3")
                .contentType("application/json; domain-name=myDomain; CHARSET=\"GBK\"")
                .addBody("中文");
        assertThat(r3.mineContentType().getCharset()).isEqualTo(Charset.forName("GBK"));
        assertThat(r3.executeAsString()).isEqualTo("ok");
        RecordedRequest req3 = server.takeRequest();
        assertThat(req3.getHeader("Content-Type")).contains("domain-name=myDomain");
        assertThat(req3.getBody().readByteArray()).isEqualTo("中文".getBytes(Charset.forName("GBK")));

        // 4) 空 Content-Type（null / 仅 "; charset=GBK"）安全推回 application/x-www-form-urlencoded 不崩溃
        ForestRequest<?> rEmpty = configuration.post("http://127.0.0.1:" + server.getPort() + "/ct-empty");
        assertThat(rEmpty.mineContentType().toStringWithoutParameters()).isEqualTo(ContentType.APPLICATION_X_WWW_FORM_URLENCODED);
        ForestRequest<?> rSemiOnly = configuration.post("http://127.0.0.1:" + server.getPort() + "/ct-semi")
                .contentType("; charset=GBK");
        assertThat(rSemiOnly.mineContentType().toStringWithoutParameters()).isEqualTo(ContentType.APPLICATION_X_WWW_FORM_URLENCODED);
        assertThat(rSemiOnly.mineContentType().getCharset()).isEqualTo(Charset.forName("GBK"));

        // 5) 显式 AbstractBodyBuilder.setBody 传入不同 MIME 时优先尊重显式参数，不被 rawContentType 覆盖
        ForestRequest<?> rExplicit = configuration.post("http://127.0.0.1:" + server.getPort() + "/explicit")
                .contentType("application/json; domain-name=myDomain");
        OkHttp3BodyBuilder okBuilder = new OkHttp3BodyBuilder();
        Request.Builder okReqBuilder = new Request.Builder().url("http://127.0.0.1:" + server.getPort() + "/explicit");
        okBuilder.setBody(okReqBuilder, rExplicit, "<a/>".getBytes(StandardCharsets.UTF_8), "UTF-8", "application/xml", false);
        assertThat(okReqBuilder.build().body().contentType().toString()).isEqualTo("application/xml");

        HttpclientBodyBuilder<HttpPost> hcBuilder = new HttpclientBodyBuilder<>();
        HttpPost hcPost = new HttpPost("http://127.0.0.1:" + server.getPort() + "/explicit");
        hcBuilder.setBody(hcPost, rExplicit, "<a/>".getBytes(StandardCharsets.UTF_8), null, "application/xml", false);
        assertThat(hcPost.getEntity().getContentType().getValue()).isEqualTo("application/xml");
        assertThat(hcPost.getEntity().getContentEncoding()).isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testDefaultAutoConverterObjectClassAcrossAllFourJsonConvertersAndInputStream() throws Exception {
        List<ForestJsonConverter> jsonConverters = Arrays.<ForestJsonConverter>asList(
                new ForestJacksonConverter(),
                new ForestFastjsonConverter(),
                new ForestFastjson2Converter(),
                new ForestGsonConverter()
        );

        for (ForestJsonConverter jsonConverter : jsonConverters) {
            ForestConfiguration conf = ForestConfiguration.createConfiguration();
            conf.setJsonConverter(jsonConverter);
            DefaultAutoConverter auto = new DefaultAutoConverter(conf);

            // 1) Object.class + 合法 JSON 对象/数组 -> 反序列化为 Map/List
            Object objMap = auto.convertToJavaObject("{\"k\":\"v\",\"n\":1}", Object.class);
            assertThat(objMap).as("converter=%s", jsonConverter.getClass().getSimpleName()).isInstanceOf(Map.class);
            assertThat(((Map<String, Object>) objMap).get("k")).isEqualTo("v");

            Object objList = auto.convertToJavaObject("[1, 2, 3]", Object.class);
            assertThat(objList).as("converter=%s", jsonConverter.getClass().getSimpleName()).isInstanceOf(List.class);
            assertThat((List<?>) objList).hasSize(3);

            // 2) Object.class + 非标准 JSON / Gson 宽松反例 "[INFO]" / HTML / 标量 / 空串 -> 安全回退原串
            assertThat(auto.convertToJavaObject("[INFO]", Object.class))
                    .as("converter=%s", jsonConverter.getClass().getSimpleName()).isEqualTo("[INFO]");
            assertThat(auto.convertToJavaObject("[INFO] server started", Object.class)).isEqualTo("[INFO] server started");
            assertThat(auto.convertToJavaObject("{broken-json}", Object.class)).isEqualTo("{broken-json}");
            assertThat(auto.convertToJavaObject("<html><body>hi</body></html>", Object.class)).isEqualTo("<html><body>hi</body></html>");
            assertThat(auto.convertToJavaObject("123", Object.class)).isEqualTo("123");
            assertThat(auto.convertToJavaObject("true", Object.class)).isEqualTo("true");
            assertThat(auto.convertToJavaObject("", Object.class)).isEqualTo("");

            // 3) 具体目标类型（POJO / Map.class）畸形 JSON 仍严格抛 ForestConvertException
            assertThatThrownBy(() -> auto.convertToJavaObject("{not-valid", StreamPayload.class))
                    .isInstanceOf(ForestConvertException.class);
        }

        // 4) 端到端 forestRequest.execute(Object.class) 自动解析 JSON 响应为 Map
        server.enqueue(new MockResponse()
                .addHeader("Content-Type", "application/json")
                .setBody("{\"hello\":\"world\"}"));
        Object executed = configuration.get("http://127.0.0.1:" + server.getPort() + "/exec-obj").execute(Object.class);
        assertThat(executed).isInstanceOf(Map.class);
        assertThat(((Map<String, Object>) executed).get("hello")).isEqualTo("world");

        // 5) 成对 (InputStream, Class, Charset) 与 (InputStream, Type, Charset)：GBK 解码 + 消费后关流 + InputStream 目标不缓冲不关流
        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        conf.setJsonConverter(new ForestJacksonConverter());
        DefaultAutoConverter auto = new DefaultAutoConverter(conf);
        byte[] gbkJson = "{\"message\":\"中文测试\",\"count\":2}".getBytes(Charset.forName("GBK"));

        AtomicBoolean closedClass = new AtomicBoolean(false);
        InputStream tracked1 = new ByteArrayInputStream(gbkJson) {
            @Override
            public void close() throws IOException {
                closedClass.set(true);
                super.close();
            }
        };
        StreamPayload p1 = auto.convertToJavaObject(tracked1, StreamPayload.class, Charset.forName("GBK"));
        assertThat(p1.getMessage()).isEqualTo("中文测试");
        assertThat(closedClass.get()).isTrue();

        AtomicBoolean closedType = new AtomicBoolean(false);
        InputStream tracked2 = new ByteArrayInputStream(gbkJson) {
            @Override
            public void close() throws IOException {
                closedType.set(true);
                super.close();
            }
        };
        StreamPayload p2 = auto.convertToJavaObject(tracked2, (Type) StreamPayload.class, Charset.forName("GBK"));
        assertThat(p2.getMessage()).isEqualTo("中文测试");
        assertThat(closedType.get()).isTrue();

        AtomicBoolean closedRaw = new AtomicBoolean(false);
        InputStream rawIn = new ByteArrayInputStream("raw-stream".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public void close() throws IOException {
                closedRaw.set(true);
                super.close();
            }
        };
        InputStream returnedIn = auto.convertToJavaObject(rawIn, InputStream.class, StandardCharsets.UTF_8);
        assertThat(returnedIn).isSameAs(rawIn);
        assertThat(closedRaw.get()).isFalse();
        returnedIn.close();
        assertThat(closedRaw.get()).isTrue();
    }

    @Test
    public void testAutoConverterSourceInputStreamNoInfiniteLoopAndBoundaries() throws Exception {
        // 1) 单字节读取：高位 UTF-8 首字节 0xE4 返回无符号 228（非负数/非死循环），后续读到底层 EOF
        AtomicBoolean underlyingClosed = new AtomicBoolean(false);
        byte[] utf8 = "中".getBytes(StandardCharsets.UTF_8); // E4 B8 AD
        InputStream tail = new ByteArrayInputStream(new byte[]{utf8[1], utf8[2]}) {
            @Override
            public void close() throws IOException {
                underlyingClosed.set(true);
                super.close();
            }
        };
        try (AutoConverterSourceInputStream in = new AutoConverterSourceInputStream(utf8[0], tail)) {
            assertThat(in.read()).isEqualTo(0xE4);
            assertThat(in.read()).isEqualTo(0xB8);
            assertThat(in.read()).isEqualTo(0xAD);
            assertThat(in.read()).isEqualTo(-1);
        }
        assertThat(underlyingClosed.get()).isTrue();

        // 2) 数组读取：len==0、len==1、底层立即 EOF 返回 1、正常拼接与越界异常
        try (AutoConverterSourceInputStream in1 = new AutoConverterSourceInputStream((byte) 'X', new ByteArrayInputStream(new byte[0]))) {
            byte[] buf = new byte[4];
            assertThat(in1.read(buf, 0, 0)).isEqualTo(0);
            assertThat(in1.read(buf, 0, 4)).isEqualTo(1);
            assertThat(buf[0]).isEqualTo((byte) 'X');
            assertThat(in1.read(buf, 0, 4)).isEqualTo(-1);
        }
        try (AutoConverterSourceInputStream in2 = new AutoConverterSourceInputStream((byte) 'A', new ByteArrayInputStream("BC".getBytes(StandardCharsets.UTF_8)))) {
            byte[] single = new byte[1];
            assertThat(in2.read(single, 0, 1)).isEqualTo(1);
            assertThat(single[0]).isEqualTo((byte) 'A');
            byte[] rest = new byte[4];
            assertThat(in2.read(rest, 0, 4)).isEqualTo(2);
            assertThat(new String(rest, 0, 2, StandardCharsets.UTF_8)).isEqualTo("BC");
            assertThatThrownBy(() -> in2.read(null, 0, 1)).isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> in2.read(rest, -1, 1)).isInstanceOf(IndexOutOfBoundsException.class);
        }
    }
}
