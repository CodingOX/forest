package com.dtflys.forest.test.http;

import com.dtflys.forest.annotation.Body;
import com.dtflys.forest.annotation.DataFile;
import com.dtflys.forest.annotation.Post;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.test.ForestClientTest;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #3 回归测试：
 * 验证 OkHttp3 与 HttpClient 双后端在声明式及编程式（单文件 / 多字段混合）上传中文文件名时，
 * 均正确输出 UTF-8 filename 与符合 RFC 5987 规范的 filename*=UTF-8'' 编码，不出现 ???? 乱码，
 * 同时保持纯 ASCII 文件名格式 100% 向后兼容。
 */
public class TestChineseFilenameUpload extends ForestClientTest {

    private static final String EXPECTED_BODY = "{\"status\":\"ok\"}";

    @Rule
    public MockWebServer server = new MockWebServer();

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private static ForestConfiguration configuration;

    private final ChineseUploadClient uploadClient;

    public interface ChineseUploadClient {

        @Post("http://localhost:{port}/upload")
        String uploadBytes(@DataFile(value = "file", fileName = "{1}") byte[] bytes, String fileName);

        @Post("http://localhost:{port}/upload-with-field")
        String uploadWithField(@DataFile(value = "file", fileName = "{1}") byte[] bytes,
                               String fileName,
                               @Body("remark") String remark);
    }

    @BeforeClass
    public static void prepareClient() {
        configuration = ForestConfiguration.createConfiguration();
    }

    public TestChineseFilenameUpload(String backend, String jsonConverter) {
        super(backend, jsonConverter, configuration);
        configuration.setVariableValue("port", server.getPort());
        this.uploadClient = configuration.createInstance(ChineseUploadClient.class);
    }

    @Test
    public void testProgrammaticSingleByteArrayChineseFilename() throws Exception {
        server.enqueue(new MockResponse().setBody(EXPECTED_BODY));

        String filename = "中文测试 文档.txt";
        String expectedRfc5987 = "filename*=UTF-8''%E4%B8%AD%E6%96%87%E6%B5%8B%E8%AF%95%20%E6%96%87%E6%A1%A3.txt";

        String result = configuration.post("http://localhost:" + server.getPort() + "/upload")
                .contentTypeMultipartFormData()
                .addFile("file", "hello-chinese-upload".getBytes(StandardCharsets.UTF_8), filename)
                .executeAsString();

        assertThat(result).isEqualTo(EXPECTED_BODY);
        RecordedRequest recorded = server.takeRequest();
        String rawBody = recorded.getBody().readUtf8();

        assertThat(rawBody).contains("Content-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"; " + expectedRfc5987);
        assertThat(rawBody).contains("hello-chinese-upload");
        assertThat(rawBody).doesNotContain("????");
    }

    @Test
    public void testProgrammaticSingleFileWithCustomChineseFilename() throws Exception {
        server.enqueue(new MockResponse().setBody(EXPECTED_BODY));

        File tempFile = temporaryFolder.newFile("ascii-temp.tmp");
        Files.write(tempFile.toPath(), "file-payload-123".getBytes(StandardCharsets.UTF_8));

        String customFilename = "自定义报告_2026.pdf";
        String expectedRfc5987 = "filename*=UTF-8''%E8%87%AA%E5%AE%9A%E4%B9%89%E6%8A%A5%E5%91%8A_2026.pdf";

        String result = configuration.post("http://localhost:" + server.getPort() + "/upload")
                .contentTypeMultipartFormData()
                .addFile("file", tempFile, customFilename)
                .executeAsString();

        assertThat(result).isEqualTo(EXPECTED_BODY);
        RecordedRequest recorded = server.takeRequest();
        String rawBody = recorded.getBody().readUtf8();

        assertThat(rawBody).contains("Content-Disposition: form-data; name=\"file\"; filename=\"" + customFilename + "\"; " + expectedRfc5987);
        assertThat(rawBody).contains("file-payload-123");
    }

    @Test
    public void testProgrammaticSingleInputStreamChineseFilename() throws Exception {
        server.enqueue(new MockResponse().setBody(EXPECTED_BODY));

        String filename = "合同(终版).docx";
        String expectedRfc5987 = "filename*=UTF-8''%E5%90%88%E5%90%8C%28%E7%BB%88%E7%89%88%29.docx";
        ByteArrayInputStream inputStream = new ByteArrayInputStream("stream-body".getBytes(StandardCharsets.UTF_8));

        String result = configuration.post("http://localhost:" + server.getPort() + "/upload")
                .contentTypeMultipartFormData()
                .addFile("file", inputStream, filename)
                .executeAsString();

        assertThat(result).isEqualTo(EXPECTED_BODY);
        RecordedRequest recorded = server.takeRequest();
        String rawBody = recorded.getBody().readUtf8();

        assertThat(rawBody).contains("Content-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"; " + expectedRfc5987);
        assertThat(rawBody).contains("stream-body");
    }

    @Test
    public void testDeclarativeUploadChineseFilenameWithFormField() throws Exception {
        server.enqueue(new MockResponse().setBody(EXPECTED_BODY));

        String filename = "头像图片.png";
        String expectedRfc5987 = "filename*=UTF-8''%E5%A4%B4%E5%83%8F%E5%9B%BE%E7%89%87.png";

        String result = uploadClient.uploadWithField(
                "png-bytes".getBytes(StandardCharsets.UTF_8),
                filename,
                "中文备注"
        );

        assertThat(result).isEqualTo(EXPECTED_BODY);
        RecordedRequest recorded = server.takeRequest();
        String rawBody = recorded.getBody().readUtf8();

        assertThat(rawBody).contains("Content-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"; " + expectedRfc5987);
        assertThat(rawBody).contains("中文备注");
    }

    @Test
    public void testAsciiFilenameRemainsBackwardCompatible() throws Exception {
        server.enqueue(new MockResponse().setBody(EXPECTED_BODY));

        String result = uploadClient.uploadBytes("ascii-body".getBytes(StandardCharsets.UTF_8), "plain-ascii.txt");

        assertThat(result).isEqualTo(EXPECTED_BODY);
        RecordedRequest recorded = server.takeRequest();
        String rawBody = recorded.getBody().readUtf8();

        assertThat(rawBody).contains("Content-Disposition: form-data; name=\"file\"; filename=\"plain-ascii.txt\"");
        assertThat(rawBody).doesNotContain("filename*=");
    }
}
