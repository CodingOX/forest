package com.dtflys.forest.test;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.serializer.SerializerFeature;
import com.dtflys.forest.Forest;
import com.dtflys.forest.annotation.JSONBody;
import com.dtflys.forest.annotation.Post;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.converter.ConvertOptions;
import com.dtflys.forest.converter.json.ForestFastjson2Converter;
import com.dtflys.forest.converter.json.ForestFastjsonConverter;
import com.dtflys.forest.converter.json.ForestGsonConverter;
import com.dtflys.forest.converter.json.ForestJacksonConverter;
import com.dtflys.forest.converter.text.DefaultTextConverter;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestBody;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.Lazy;
import com.dtflys.forest.http.body.ByteArrayRequestBody;
import com.dtflys.forest.http.body.InputStreamRequestBody;
import com.dtflys.forest.http.body.StringRequestBody;
import com.dtflys.forest.reflection.ConstantVariable;
import com.dtflys.forest.utils.RecordUtils;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #32 回归测试：
 * 1. DefaultTextConverter / ForestJsonConverter 透传 BinaryRequestBody（gzip byte[] / InputStream）不被 UTF-8 往返破坏；
 * 2. InputStreamRequestBody 继承 BinaryRequestBody、一次性消费 Fail-Fast、StreamHolder 换流隔离与异常关闭保护；
 * 3. Fastjson 1 兼容 Java record（顶层、嵌套、POJO 字段全局预热隔离、List、@JSONField、自引用/共享实例）；
 * 4. Fastjson 1 / Fastjson 2 / Jackson 对 record 与 POJO 中 Lazy 属性（含 @JsonProperty / @JsonIgnoreProperties / NON_NULL）的展开。
 */
public class TestIssue32BinaryBodyAndRecordFixes {

    @Rule
    public MockWebServer server = new MockWebServer();

    public interface RecordBodyClient {
        @Post("http://127.0.0.1:{0}/record")
        String postRecord(int port, @JSONBody Object payload);
    }

    @JsonIgnoreProperties({"ignoredLazy"})
    public static class AnnotatedLazyPojo {
        private final String plain;
        private final Lazy<String> token;
        private final Lazy<String> ignoredLazy;
        private final Lazy<String> nullLazy;

        public AnnotatedLazyPojo(String plain, Lazy<String> token, Lazy<String> ignoredLazy, Lazy<String> nullLazy) {
            this.plain = plain;
            this.token = token;
            this.ignoredLazy = ignoredLazy;
            this.nullLazy = nullLazy;
        }

        public String getPlain() {
            return plain;
        }

        @JsonProperty("access_token")
        public Lazy<String> getToken() {
            return token;
        }

        public Lazy<String> getIgnoredLazy() {
            return ignoredLazy;
        }

        @JsonProperty("optional_val")
        public Lazy<String> getNullLazy() {
            return nullLazy;
        }
    }

    private static byte[] gzip(String text) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (GZIPOutputStream gos = new GZIPOutputStream(baos)) {
            gos.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return baos.toByteArray();
    }

    private static String gunzip(byte[] compressed) throws IOException {
        try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = gis.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    @Test
    public void testTextAndJsonEncodersPreserveGzipBinaryBytesAcrossBothBackends() throws Exception {
        final String xmlPayload = "<order><id>10086</id><memo>中文压缩测试</memo></order>";
        final byte[] gzipBytes = gzip(xmlPayload);
        // 确认 gzip 魔数含非 UTF-8 字节（0x1f 0x8b）
        assertThat(gzipBytes[0]).isEqualTo((byte) 0x1f);
        assertThat(gzipBytes[1]).isEqualTo((byte) 0x8b);

        for (String backend : Arrays.asList("okhttp3", "httpclient")) {
            ForestConfiguration config = ForestConfiguration.createConfiguration();
            config.setBackendName(backend);

            // 1) Content-Type: text/plain + byte[]（走 DefaultTextConverter）
            server.enqueue(new MockResponse().setBody("ok-text-bytes"));
            String r1 = config.post("http://127.0.0.1:" + server.getPort() + "/text-gzip")
                    .addHeader("Content-Type", "text/plain")
                    .addHeader("Content-Encoding", "gzip")
                    .addBody(gzipBytes)
                    .executeAsString();
            assertThat(r1).isEqualTo("ok-text-bytes");
            RecordedRequest rec1 = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(rec1.getBody().readByteArray()).containsExactly(gzipBytes);
            assertThat(gunzip(gzipBytes)).isEqualTo(xmlPayload);

            // 2) Content-Type: text/plain + InputStream（走 DefaultTextConverter + InputStreamRequestBody）
            server.enqueue(new MockResponse().setBody("ok-text-stream"));
            AtomicBoolean closed = new AtomicBoolean(false);
            InputStream tracked = new ByteArrayInputStream(gzipBytes) {
                @Override
                public void close() throws IOException {
                    closed.set(true);
                    super.close();
                }
            };
            String r2 = config.post("http://127.0.0.1:" + server.getPort() + "/text-stream")
                    .addHeader("Content-Type", "text/plain")
                    .addHeader("Content-Encoding", "gzip")
                    .addBody(tracked)
                    .executeAsString();
            assertThat(r2).isEqualTo("ok-text-stream");
            assertThat(closed.get()).isTrue();
            RecordedRequest rec2 = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(rec2.getBody().readByteArray()).containsExactly(gzipBytes);

            // 3) Content-Type: application/json + InputStream（走 ForestJsonConverter）
            server.enqueue(new MockResponse().setBody("ok-json-stream"));
            String r3 = config.post("http://127.0.0.1:" + server.getPort() + "/json-stream")
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Content-Encoding", "gzip")
                    .addBody(new ByteArrayInputStream(gzipBytes))
                    .executeAsString();
            assertThat(r3).isEqualTo("ok-json-stream");
            RecordedRequest rec3 = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(rec3.getBody().readByteArray()).containsExactly(gzipBytes);
        }
    }

    @Test
    public void testTextEncoderMultiPartMixedAndPureTextUtf16SingleBom() throws Exception {
        DefaultTextConverter converter = new DefaultTextConverter();
        byte[] binary = gzip("mixed-payload");

        // 混合体：String + Binary -> 保留完整原始字节
        ForestRequest<?> req1 = Forest.post("http://127.0.0.1/mixed");
        ForestBody mixed = new ForestBody(req1);
        mixed.add(new StringRequestBody(new ConstantVariable("HDR:")));
        mixed.add(new ByteArrayRequestBody(binary));
        byte[] encodedMixed = converter.encodeRequestBody(mixed, StandardCharsets.UTF_8, ConvertOptions.defaultOptions());
        byte[] expected = new byte[4 + binary.length];
        System.arraycopy("HDR:".getBytes(StandardCharsets.UTF_8), 0, expected, 0, 4);
        System.arraycopy(binary, 0, expected, 4, binary.length);
        assertThat(encodedMixed).containsExactly(expected);

        // 纯文本多段 + UTF-16：仅头部产生一次 BOM，不重复写入 BOM
        ForestRequest<?> req2 = Forest.post("http://127.0.0.1/utf16");
        ForestBody pureText = new ForestBody(req2);
        pureText.add(new StringRequestBody(new ConstantVariable("AB")));
        pureText.add(new StringRequestBody(new ConstantVariable("CD")));
        byte[] encodedUtf16 = converter.encodeRequestBody(pureText, StandardCharsets.UTF_16, ConvertOptions.defaultOptions());
        assertThat(encodedUtf16).containsExactly("ABCD".getBytes(StandardCharsets.UTF_16));
    }

    @Test
    public void testInputStreamRequestBodyFailFastCloneIsolationAndSuppressedClose() {
        // 1) null stream 安全返回空字节
        InputStreamRequestBody nullBody = new InputStreamRequestBody(null);
        assertThat(nullBody.getByteArray()).isEmpty();

        // 2) 首次读取成功，二次读取与 clone 均快速失败
        InputStreamRequestBody original = new InputStreamRequestBody(
                new ByteArrayInputStream("hello-once".getBytes(StandardCharsets.UTF_8)));
        InputStreamRequestBody cloned = original.clone();
        assertThat(original.getByteArray()).isEqualTo("hello-once".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(original::getByteArray)
                .isInstanceOf(ForestRuntimeException.class)
                .hasMessageContaining("one-shot");
        assertThatThrownBy(cloned::getByteArray)
                .isInstanceOf(ForestRuntimeException.class)
                .hasMessageContaining("one-shot");

        // 3) 换流隔离：original.setInputStream 替换全新 StreamHolder，不影响历史 cloned 的已消费状态
        original.setInputStream(new ByteArrayInputStream("second-stream".getBytes(StandardCharsets.UTF_8)));
        assertThatThrownBy(cloned::getByteArray)
                .isInstanceOf(ForestRuntimeException.class)
                .hasMessageContaining("one-shot");
        assertThat(original.getByteArray()).isEqualTo("second-stream".getBytes(StandardCharsets.UTF_8));

        // 4) 读异常 + 关流异常同时发生时，保留主异常并将关流异常挂载为 suppressed
        IOException readFail = new IOException("read-boom");
        IOException closeFail = new IOException("close-boom");
        InputStream broken = new InputStream() {
            @Override
            public int read() throws IOException {
                throw readFail;
            }

            @Override
            public void close() throws IOException {
                throw closeFail;
            }
        };
        InputStreamRequestBody brokenBody = new InputStreamRequestBody(broken);
        assertThatThrownBy(brokenBody::getByteArray)
                .isInstanceOf(ForestRuntimeException.class)
                .hasCause(readFail)
                .satisfies(ex -> assertThat(ex.getCause().getSuppressed()).contains(closeFail));
    }

    @Test
    public void testInputStreamRequestBodyRetryFailsFastOnBothBackends() {
        for (String backend : Arrays.asList("okhttp3", "httpclient")) {
            ForestConfiguration config = ForestConfiguration.createConfiguration();
            config.setBackendName(backend);
            config.setMaxRetryCount(1);
            config.setMaxRetryInterval(10);
            server.enqueue(new MockResponse().setResponseCode(500).setBody("err"));

            assertThatThrownBy(() -> config.post("http://127.0.0.1:" + server.getPort() + "/retry-stream")
                    .addHeader("Content-Type", "text/plain")
                    .addBody(new ByteArrayInputStream("once-only-payload".getBytes(StandardCharsets.UTF_8)))
                    .executeAsString())
                    .isInstanceOf(ForestRuntimeException.class)
                    .hasMessageContaining("one-shot");
        }
    }

    @Test
    public void testJacksonLazyPojoRespectsJsonPropertyJsonIgnorePropertiesAndNonNull() {
        ForestJacksonConverter jackson = new ForestJacksonConverter();
        ForestRequest<?> req = Forest.post("http://127.0.0.1/lazy-pojo");
        AnnotatedLazyPojo pojo = new AnnotatedLazyPojo(
                "ok",
                r -> "secret-token",
                r -> "should-never-appear",
                r -> null
        );
        Map<String, Object> map = jackson.convertObjectToMap(pojo, req, ConvertOptions.defaultOptions());
        assertThat(map).containsEntry("plain", "ok");
        assertThat(map).containsEntry("access_token", "secret-token");
        // 不应留下 Java 原始属性名双键
        assertThat(map).doesNotContainKey("token");
        // 类级 @JsonIgnoreProperties 必须生效，不可重新写回
        assertThat(map).doesNotContainKey("ignoredLazy");
        // 求值为 null 且处于默认 NON_NULL 策略下，应移除 LazySerializer 的 null 占位
        assertThat(map).doesNotContainKey("optional_val");
    }

    @Test
    public void testJavaRecordSerializationAcrossConvertersAndCycleSafety() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        Assume.assumeTrue("Requires JDK 16+ runtime with JavaCompiler to compile real Java record",
                compiler != null && isJdk16OrHigher());

        Path tempDir = Files.createTempDirectory("forest-issue32-records");
        try {
            String source = ""
                    + "package com.dtflys.forest.test.dynrec;\n"
                    + "import com.alibaba.fastjson.annotation.JSONField;\n"
                    + "import com.dtflys.forest.http.Lazy;\n"
                    + "import com.fasterxml.jackson.annotation.JsonIgnoreProperties;\n"
                    + "import com.fasterxml.jackson.annotation.JsonProperty;\n"
                    + "import java.util.Date;\n"
                    + "import java.util.List;\n"
                    + "public class RecordFixtures {\n"
                    + "    public record InnerRec(String code, int count) {}\n"
                    + "    public record UserRec(\n"
                    + "            @JSONField(name = \"user_name\") String name,\n"
                    + "            @JSONField(serialize = false) String secret,\n"
                    + "            @JSONField(format = \"yyyy/MM/dd\") Date birthday,\n"
                    + "            InnerRec inner\n"
                    + "    ) {}\n"
                    + "    public static class WrapperPojo {\n"
                    + "        private InnerRec inner;\n"
                    + "        public WrapperPojo(InnerRec inner) { this.inner = inner; }\n"
                    + "        public InnerRec getInner() { return inner; }\n"
                    + "        public void setInner(InnerRec inner) { this.inner = inner; }\n"
                    + "    }\n"
                    + "    public record NodeRec(String id, List<Object> children) {}\n"
                    + "    @JsonIgnoreProperties({\"hidden\"})\n"
                    + "    public record LazyRec(\n"
                    + "            String title,\n"
                    + "            @JsonProperty(\"lazy_token\") @JSONField(name = \"lazy_token\") Lazy<String> token,\n"
                    + "            Lazy<String> hidden\n"
                    + "    ) {}\n"
                    + "}\n";
            Path pkgDir = tempDir.resolve("com/dtflys/forest/test/dynrec");
            Files.createDirectories(pkgDir);
            Path javaFile = pkgDir.resolve("RecordFixtures.java");
            Files.write(javaFile, source.getBytes(StandardCharsets.UTF_8));

            int rc = compiler.run(null, null, null,
                    "-cp", System.getProperty("java.class.path"),
                    "-d", tempDir.toString(),
                    javaFile.toString());
            assertThat(rc).as("Dynamic record compilation should succeed on JDK 16+").isZero();

            try (URLClassLoader loader = new URLClassLoader(new URL[]{tempDir.toUri().toURL()}, getClass().getClassLoader())) {
                Class<?> innerCls = loader.loadClass("com.dtflys.forest.test.dynrec.RecordFixtures$InnerRec");
                Class<?> userCls = loader.loadClass("com.dtflys.forest.test.dynrec.RecordFixtures$UserRec");
                Class<?> wrapperCls = loader.loadClass("com.dtflys.forest.test.dynrec.RecordFixtures$WrapperPojo");
                Class<?> nodeCls = loader.loadClass("com.dtflys.forest.test.dynrec.RecordFixtures$NodeRec");
                Class<?> lazyRecCls = loader.loadClass("com.dtflys.forest.test.dynrec.RecordFixtures$LazyRec");

                assertThat(RecordUtils.isRecord(innerCls)).isTrue();
                assertThat(RecordUtils.isRecord(wrapperCls)).isFalse();

                Object inner = innerCls.getDeclaredConstructor(String.class, int.class).newInstance("A1", 7);
                Date birthday = new SimpleDateFormat("yyyy-MM-dd").parse("2025-05-01");
                Object user = userCls.getDeclaredConstructor(String.class, String.class, Date.class, innerCls)
                        .newInstance("alice", "top-secret", birthday, inner);
                Object wrapper = wrapperCls.getDeclaredConstructor(innerCls).newInstance(inner);

                // 故意先在全局 Fastjson SerializeConfig 上预热 WrapperPojo，验证隔离缓存不被全局 ASMSerializer 污染
                String pollutedGlobal = JSON.toJSONString(wrapper);
                assertThat(pollutedGlobal).isEqualTo("{\"inner\":{}}");

                ForestFastjsonConverter fj1 = new ForestFastjsonConverter();
                // 1) 全局预热后，ForestFastjsonConverter 依然能正确序列化 POJO 内嵌的 record
                assertThat(fj1.encodeToString(wrapper)).isEqualTo("{\"inner\":{\"code\":\"A1\",\"count\":7}}");
                // 2) 顶层 record + 嵌套 record + @JSONField(name/serialize/format)
                String userJson = fj1.encodeToString(user);
                assertThat(userJson).contains("\"user_name\":\"alice\"");
                assertThat(userJson).contains("\"birthday\":\"2025/05/01\"");
                assertThat(userJson).contains("\"inner\":{\"code\":\"A1\",\"count\":7}");
                assertThat(userJson).doesNotContain("top-secret").doesNotContain("secret");
                // 3) List<Record> 与 convertObjectToMap
                assertThat(fj1.encodeToString(Collections.singletonList(inner)))
                        .isEqualTo("[{\"code\":\"A1\",\"count\":7}]");
                Map<String, Object> userMap = fj1.convertObjectToMap(user);
                assertThat(userMap).containsEntry("user_name", "alice").doesNotContainKey("secret");

                // 4) 共享实例与自引用循环安全（DisableCircularReferenceDetect 开启 vs 关闭）
                Map<String, Object> sharedMap = new LinkedHashMap<>();
                sharedMap.put("a", inner);
                sharedMap.put("b", inner);
                assertThat(fj1.encodeToString(sharedMap))
                        .isEqualTo("{\"a\":{\"code\":\"A1\",\"count\":7},\"b\":{\"code\":\"A1\",\"count\":7}}");

                List<Object> children = new ArrayList<>();
                Object cyclicNode = nodeCls.getDeclaredConstructor(String.class, List.class).newInstance("root", children);
                children.add(cyclicNode);
                // 关闭循环检测时抛包装异常，开启循环检测时安全写出 $ref 不栈溢出，且不影响后续序列化
                assertThatThrownBy(() -> fj1.encodeToString(cyclicNode))
                        .isInstanceOf(ForestRuntimeException.class);
                ForestFastjsonConverter fj1Ref = new ForestFastjsonConverter();
                fj1Ref.setSerializerFeature(null);
                String refJson = fj1Ref.encodeToString(cyclicNode);
                assertThat(refJson).contains("\"$ref\"").contains("\"id\":\"root\"");
                assertThat(fj1Ref.encodeToString(inner)).isEqualTo("{\"code\":\"A1\",\"count\":7}");

                // 5) 双后端通过 @JSONBody 发送 record（使用 Fastjson 1）
                for (String backend : Arrays.asList("okhttp3", "httpclient")) {
                    ForestConfiguration cfg = ForestConfiguration.createConfiguration();
                    cfg.setBackendName(backend);
                    cfg.setJsonConverter(new ForestFastjsonConverter());
                    RecordBodyClient client = cfg.createInstance(RecordBodyClient.class);
                    server.enqueue(new MockResponse().setBody("ok"));
                    assertThat(client.postRecord(server.getPort(), user)).isEqualTo("ok");
                    RecordedRequest rec = server.takeRequest(5, TimeUnit.SECONDS);
                    String sent = rec.getBody().readUtf8();
                    assertThat(sent).contains("\"user_name\":\"alice\"");
                    assertThat(sent).contains("\"inner\":{\"code\":\"A1\",\"count\":7}");
                }

                // 6) record 中的 Lazy 组件在 Fastjson1 / Fastjson2 / Jackson 中均可正确展开
                Constructor<?> lazyCtor = lazyRecCls.getDeclaredConstructor(String.class, Lazy.class, Lazy.class);
                Object lazyRec = lazyCtor.newInstance("doc", (Lazy<String>) r -> "tok-123", (Lazy<String>) r -> "secret-hidden");
                ForestRequest<?> dummyReq = Forest.post("http://127.0.0.1/lazy-rec");

                Map<String, Object> fj1LazyMap = fj1.convertObjectToMap(lazyRec, dummyReq, ConvertOptions.defaultOptions());
                assertThat(fj1LazyMap).containsEntry("title", "doc").containsEntry("lazy_token", "tok-123");

                ForestFastjson2Converter fj2 = new ForestFastjson2Converter();
                Map<String, Object> fj2LazyMap = fj2.convertObjectToMap(lazyRec, dummyReq, ConvertOptions.defaultOptions());
                assertThat(fj2LazyMap).containsEntry("title", "doc").containsEntry("lazy_token", "tok-123");

                ForestJacksonConverter jackson = new ForestJacksonConverter();
                Map<String, Object> jacksonLazyMap = jackson.convertObjectToMap(lazyRec, dummyReq, ConvertOptions.defaultOptions());
                assertThat(jacksonLazyMap)
                        .containsEntry("title", "doc")
                        .containsEntry("lazy_token", "tok-123")
                        .doesNotContainKey("token")
                        .doesNotContainKey("hidden");

                // 7) Gson 同步验证普通 record 序列化不为空
                ForestGsonConverter gson = new ForestGsonConverter();
                assertThat(gson.encodeToString(inner)).contains("\"code\":\"A1\"").contains("\"count\":7");
            }
        } finally {
            deleteRecursively(tempDir.toFile());
        }
    }

    private static boolean isJdk16OrHigher() {
        String ver = System.getProperty("java.specification.version", "8");
        if (ver.startsWith("1.")) {
            return false;
        }
        try {
            return Integer.parseInt(ver.split("\\.")[0]) >= 16;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        file.delete();
    }
}
