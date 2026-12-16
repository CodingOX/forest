package com.dtflys.forest.test;

import com.dtflys.forest.annotation.DecompressGzip;
import com.dtflys.forest.annotation.Get;
import com.dtflys.forest.annotation.Var;
import com.dtflys.forest.backend.httpclient.HttpclientBackend;
import com.dtflys.forest.backend.okhttp3.OkHttp3Backend;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.extensions.DownloadFile;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.http.UnclosedResponse;
import com.dtflys.forest.utils.GzipUtils;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okio.Buffer;
import org.apache.commons.io.IOUtils;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collection;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #26 离线回归测试：@DecompressGzip 双后端条件、编码控制权、非 String 返回类型、@DownloadFile 与 2 字节魔数分流
 */
@RunWith(Parameterized.class)
public class TestIssue26DecompressGzipFixes {

    @Rule
    public MockWebServer server = new MockWebServer();

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private final String backendName;

    public TestIssue26DecompressGzipFixes(String backendName) {
        this.backendName = backendName;
    }

    @Parameterized.Parameters(name = "{0}")
    public static Collection<Object[]> backends() {
        return Arrays.asList(new Object[][]{
                {OkHttp3Backend.NAME},
                {HttpclientBackend.NAME}
        });
    }

    private ForestConfiguration newConfig() {
        ForestConfiguration config = ForestConfiguration.createConfiguration();
        config.setBackendName(backendName);
        config.setCacheEnabled(false);
        config.setLogEnabled(false);
        return config;
    }

    public static class UserPayload {
        private String name;
        private int count;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public int getCount() {
            return count;
        }

        public void setCount(int count) {
            this.count = count;
        }
    }

    public interface Issue26Client {
        @Get(url = "http://127.0.0.1:{port}/json", headers = {"Accept-Encoding: gzip"})
        @DecompressGzip
        UserPayload getPojoWithExplicitHeader(@Var("port") int port);

        @Get(url = "http://127.0.0.1:{port}/json")
        UserPayload getPojoDefaultNoAnnotation(@Var("port") int port);

        @Get(url = "http://127.0.0.1:{port}/json", headers = {"Accept-Encoding: gzip"})
        Map<String, Object> getMapDefault(@Var("port") int port);

        @Get(url = "http://127.0.0.1:{port}/raw", headers = {"Accept-Encoding: gzip"})
        @DecompressGzip
        byte[] getDecompressedBytes(@Var("port") int port);

        @Get(url = "http://127.0.0.1:{port}/raw", headers = {"Accept-Encoding: gzip"})
        @DecompressGzip(false)
        byte[] getRawGzipBytesWithExplicitHeader(@Var("port") int port);

        @Get(url = "http://127.0.0.1:{port}/raw")
        @DecompressGzip(false)
        byte[] getRawGzipBytesWithoutAcceptEncoding(@Var("port") int port);

        @Get(url = "http://127.0.0.1:{port}/raw", headers = {"Accept-Encoding: gzip"})
        @DecompressGzip(value = true, encoding = "br")
        byte[] getWithNonGzipEncodingConfig(@Var("port") int port);

        @Get(url = "http://127.0.0.1:{port}/stream", headers = {"Accept-Encoding: gzip"})
        @DecompressGzip
        InputStream getDecompressedStream(@Var("port") int port);

        @Get(url = "http://127.0.0.1:{port}/stream", headers = {"Accept-Encoding: gzip"})
        @DecompressGzip(false)
        InputStream getRawGzipStream(@Var("port") int port);

        @Get(url = "http://127.0.0.1:{port}/download", headers = {"Accept-Encoding: gzip"})
        @DownloadFile(dir = "{dir}", filename = "decompressed.txt")
        File downloadGzipFile(@Var("port") int port, @Var("dir") String dir);

        @Get(url = "http://127.0.0.1:{port}/fake502", headers = {"Accept-Encoding: gzip"})
        ForestResponse<String> getFakeGzip502(@Var("port") int port);

        @Get(url = "http://127.0.0.1:{port}/fake502-retry", headers = {"Accept-Encoding: gzip"}, retryCount = 1)
        ForestResponse<String> getFakeGzip502WithRetry(@Var("port") int port);

        @Get(url = "http://127.0.0.1:{port}/corrupt", headers = {"Accept-Encoding: gzip"})
        String getCorruptGzip(@Var("port") int port);

        @Get(url = "http://127.0.0.1:{port}/empty", headers = {"Accept-Encoding: gzip"})
        ForestResponse<String> getEmptyGzip(@Var("port") int port);

        @Get(url = "http://127.0.0.1:{port}/unclosed", headers = {"Accept-Encoding: gzip"})
        UnclosedResponse getUnclosedGzip(@Var("port") int port);
    }

    private static MockResponse gzipMockResponse(String contentEncoding, byte[] plainBytes) {
        byte[] gzipped = GzipUtils.compressGzip(plainBytes);
        return new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json; charset=UTF-8")
                .setHeader("Content-Encoding", contentEncoding)
                .setBody(new Buffer().write(gzipped));
    }

    @Test
    public void testGzipDecompressAllReturnTypesAndAliases() throws Exception {
        ForestConfiguration config = newConfig();
        Issue26Client client = config.createInstance(Issue26Client.class);
        String json = "{\"name\":\"forest-gzip\",\"count\":42}";
        byte[] plainBytes = json.getBytes(StandardCharsets.UTF_8);

        // 1. POJO + 显式 @DecompressGzip + Accept-Encoding: gzip
        server.enqueue(gzipMockResponse("gzip", plainBytes));
        UserPayload pojo1 = client.getPojoWithExplicitHeader(server.getPort());
        assertThat(pojo1).isNotNull();
        assertThat(pojo1.getName()).isEqualTo("forest-gzip");
        assertThat(pojo1.getCount()).isEqualTo(42);

        // 2. POJO + 无注解默认自动解压 + x-gzip 别名（无手写 Accept-Encoding）
        server.enqueue(gzipMockResponse("x-gzip", plainBytes));
        UserPayload pojo2 = client.getPojoDefaultNoAnnotation(server.getPort());
        assertThat(pojo2).isNotNull();
        assertThat(pojo2.getName()).isEqualTo("forest-gzip");
        assertThat(pojo2.getCount()).isEqualTo(42);

        // 3. Map + 历史兼容组合头 gzip, deflate（单层 gzip 实体）
        server.enqueue(gzipMockResponse("gzip, deflate", plainBytes));
        Map<String, Object> map = client.getMapDefault(server.getPort());
        assertThat(map).containsEntry("name", "forest-gzip");

        // 4. byte[] 解压
        server.enqueue(gzipMockResponse("gzip", plainBytes));
        byte[] decodedBytes = client.getDecompressedBytes(server.getPort());
        assertThat(new String(decodedBytes, StandardCharsets.UTF_8)).isEqualTo(json);

        // 5. InputStream 解压
        server.enqueue(gzipMockResponse("gzip", plainBytes));
        try (InputStream in = client.getDecompressedStream(server.getPort())) {
            assertThat(IOUtils.toString(in, StandardCharsets.UTF_8)).isEqualTo(json);
        }
    }

    @Test
    public void testDecompressGzipFalseAndNonGzipEncodingPreserveRawPayload() throws Exception {
        ForestConfiguration config = newConfig();
        Issue26Client client = config.createInstance(Issue26Client.class);
        byte[] plainBytes = "raw-gzip-payload-1234567890".getBytes(StandardCharsets.UTF_8);
        byte[] expectedGzipped = GzipUtils.compressGzip(plainBytes);

        // 1. 有手写 Accept-Encoding + @DecompressGzip(false) -> 保留原始 gzip 字节
        server.enqueue(new MockResponse()
                .setHeader("Content-Encoding", "gzip")
                .setBody(new Buffer().write(expectedGzipped)));
        byte[] raw1 = client.getRawGzipBytesWithExplicitHeader(server.getPort());
        assertThat(GzipUtils.isGzipMagic(raw1)).isTrue();
        assertThat(raw1).isEqualTo(expectedGzipped);
        server.takeRequest();

        // 2. 无手写 Accept-Encoding + @DecompressGzip(false) -> OkHttp3 显式发送 identity，且即使服务端仍返 gzip 也不解压
        server.enqueue(new MockResponse()
                .setHeader("Content-Encoding", "gzip")
                .setBody(new Buffer().write(expectedGzipped)));
        byte[] raw2 = client.getRawGzipBytesWithoutAcceptEncoding(server.getPort());
        assertThat(GzipUtils.isGzipMagic(raw2)).isTrue();
        assertThat(raw2).isEqualTo(expectedGzipped);
        RecordedRequest req2 = server.takeRequest();
        if (OkHttp3Backend.NAME.equals(backendName)) {
            assertThat(req2.getHeader("Accept-Encoding")).isEqualTo("identity");
        }

        // 3. @DecompressGzip(false) + InputStream -> 保留原始 gzip 流
        server.enqueue(new MockResponse()
                .setHeader("Content-Encoding", "gzip")
                .setBody(new Buffer().write(expectedGzipped)));
        try (InputStream in = client.getRawGzipStream(server.getPort())) {
            byte[] streamRaw = IOUtils.toByteArray(in);
            assertThat(GzipUtils.isGzipMagic(streamRaw)).isTrue();
            assertThat(streamRaw).isEqualTo(expectedGzipped);
        }
        server.takeRequest();

        // 4. @DecompressGzip(encoding = "br") -> 不按 gzip 解压
        server.enqueue(new MockResponse()
                .setHeader("Content-Encoding", "gzip")
                .setBody(new Buffer().write(expectedGzipped)));
        byte[] rawBr = client.getWithNonGzipEncodingConfig(server.getPort());
        assertThat(GzipUtils.isGzipMagic(rawBr)).isTrue();
        assertThat(rawBr).isEqualTo(expectedGzipped);
    }

    @Test
    public void testDownloadFileWithGzipAndExplicitContentLengthSucceeds() throws Exception {
        ForestConfiguration config = newConfig();
        Issue26Client client = config.createInstance(Issue26Client.class);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 400; i++) {
            sb.append("forest-gzip-download-line-").append(i).append('\n');
        }
        byte[] plainBytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        byte[] gzipped = GzipUtils.compressGzip(plainBytes);
        // 明确校验压缩长度远小于明文长度，确保此前按压缩 Content-Length 校验必触发 EOFException
        assertThat(gzipped.length).isLessThan(plainBytes.length / 2);

        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/octet-stream")
                .setHeader("Content-Encoding", "gzip")
                .setHeader("Content-Length", String.valueOf(gzipped.length))
                .setBody(new Buffer().write(gzipped)));

        File dir = tempFolder.newFolder("dl-" + backendName);
        File saved = client.downloadGzipFile(server.getPort(), dir.getAbsolutePath());
        assertThat(saved).exists();
        assertThat(Files.readAllBytes(saved.toPath())).isEqualTo(plainBytes);
    }

    @Test
    public void testFakeGzip502PlainTextDoesNotBreakResponseOrRetry() {
        ForestConfiguration config = newConfig();
        Issue26Client client = config.createInstance(Issue26Client.class);

        // 1. 网关 502 返回明文却保留 Content-Encoding: gzip -> 不在构造器抛异常，完整返回 ForestResponse
        server.enqueue(new MockResponse()
                .setResponseCode(502)
                .setHeader("Content-Type", "text/plain; charset=UTF-8")
                .setHeader("Content-Encoding", "gzip")
                .setBody("502 Bad Gateway Plaintext"));
        ForestResponse<String> errResp = client.getFakeGzip502(server.getPort());
        assertThat(errResp.getStatusCode()).isEqualTo(502);
        assertThat(errResp.isError()).isTrue();
        assertThat(errResp.getContent()).isEqualTo("502 Bad Gateway Plaintext");

        // 2. 带重试时 502 伪 GZIP 触发重试并由第二次 200 正常 gzip 响应成功返回
        server.enqueue(new MockResponse()
                .setResponseCode(502)
                .setHeader("Content-Type", "text/plain; charset=UTF-8")
                .setHeader("Content-Encoding", "gzip")
                .setBody("502 gateway html"));
        server.enqueue(gzipMockResponse("gzip", "recovered-ok".getBytes(StandardCharsets.UTF_8)));
        ForestResponse<String> retryResp = client.getFakeGzip502WithRetry(server.getPort());
        assertThat(retryResp.isSuccess()).isTrue();
        assertThat(retryResp.getResult()).isEqualTo("recovered-ok");
    }

    @Test
    public void testCorruptGzipMagicThrowsAndEmptyGzipAndStreamToBytesWork() throws Exception {
        ForestConfiguration config = newConfig();
        Issue26Client client = config.createInstance(Issue26Client.class);

        // 1. 真实魔数 0x1f 0x8b 但中途截断损坏 -> 必须抛异常而不是静默返回脏数据
        byte[] corrupt = new byte[]{(byte) 0x1f, (byte) 0x8b, 0x08, 0x00, 0x01, 0x02};
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/plain; charset=UTF-8")
                .setHeader("Content-Encoding", "gzip")
                .setBody(new Buffer().write(corrupt)));
        assertThatThrownBy(() -> client.getCorruptGzip(server.getPort()))
                .isInstanceOf(Throwable.class);

        // 2. 空字节体 + Content-Encoding: gzip -> 不抛 EOFException
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Encoding", "gzip")
                .setBody(""));
        ForestResponse<String> emptyResp = client.getEmptyGzip(server.getPort());
        assertThat(emptyResp.isSuccess()).isTrue();
        assertThat(emptyResp.getContent()).isEmpty();

        // 3. UnclosedResponse 先调 getInputStream() 再调 getByteArray() -> 复用已包装流且不二次解压
        byte[] plain = "unclosed-stream-to-bytes".getBytes(StandardCharsets.UTF_8);
        server.enqueue(gzipMockResponse("gzip", plain));
        try (UnclosedResponse unclosed = client.getUnclosedGzip(server.getPort())) {
            InputStream in = unclosed.getInputStream();
            assertThat(in).isNotNull();
            byte[] all = unclosed.getByteArray();
            assertThat(new String(all, StandardCharsets.UTF_8)).isEqualTo("unclosed-stream-to-bytes");
            assertThat(unclosed.readAsString()).isEqualTo("unclosed-stream-to-bytes");
        }
    }
}
