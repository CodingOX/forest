package com.dtflys.forest.test;

import com.dtflys.forest.annotation.BinaryBody;
import com.dtflys.forest.annotation.Body;
import com.dtflys.forest.annotation.DataFile;
import com.dtflys.forest.annotation.Post;
import com.dtflys.forest.annotation.Var;
import com.dtflys.forest.backend.ContentType;
import com.dtflys.forest.backend.okhttp3.body.OkHttpMultipartBody;
import com.dtflys.forest.backend.okhttp3.body.OkHttpOneShotMultipartBody;
import com.dtflys.forest.backend.okhttp3.body.OkHttpProgressBinaryBody;
import com.dtflys.forest.backend.okhttp3.body.OkHttpStreamingBody;
import com.dtflys.forest.backend.okhttp3.body.OkHttpTextPartBody;
import com.dtflys.forest.backend.okhttp3.logging.OkHttp3LogBodyMessage;
import com.dtflys.forest.callback.OnProgress;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.converter.ConvertOptions;
import com.dtflys.forest.converter.ForestEncoder;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.extensions.DownloadFile;
import com.dtflys.forest.handler.LifeCycleHandler;
import com.dtflys.forest.http.ForestBody;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.logging.DefaultLogHandler;
import com.dtflys.forest.logging.ForestLogger;
import com.dtflys.forest.multipart.ByteArrayMultipart;
import com.dtflys.forest.multipart.ForestMultipart;
import com.dtflys.forest.multipart.ForestMultipartFactory;
import com.dtflys.forest.multipart.InputStreamMultipart;
import com.dtflys.forest.utils.ForestDataType;
import com.dtflys.forest.utils.ForestProgress;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okio.BufferedSink;
import okio.Okio;
import org.apache.commons.fileupload.FileItem;
import org.apache.commons.fileupload.RequestContext;
import org.apache.commons.fileupload.disk.DiskFileItemFactory;
import org.apache.commons.fileupload.servlet.ServletFileUpload;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #29 回归测试：
 * 1. ForestMultipartFactory 接口/父类 isAssignableFrom 匹配、null 元素跳过、Byte[] 拆箱与 setFileName 笔误修复
 * 2. Multipart boundary 生成/回写、非 boundary 参数保留、空表单/全 null 字段双后端对称
 * 3. 二进制直传上传 OnProgress（含 0 字节、非正步长、写失败不报完成、空响应不覆盖上传完成、下载 POST 不误报）
 * 4. 一次性 InputStream 上传 isOneShot 透传、未知长度完成回调与重试拦截
 * 5. OkHttp3 表单文本字段日志输出与 64 KiB 截断、文件/未知 part 不触发 writeTo
 */
@RunWith(Parameterized.class)
public class TestIssue29UploadMultipartFixes {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private MockWebServer server;
    private ForestConfiguration configuration;
    private final String backendName;

    public TestIssue29UploadMultipartFixes(String backendName) {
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
        ForestMultipartFactory.registerFactory(CustomUploadFile.class, CustomUploadMultipart.class);
    }

    @After
    public void tearDown() throws IOException {
        if (server != null) {
            server.shutdown();
        }
    }

    public interface CustomUploadFile {
        String name();
        byte[] bytes();
    }

    public static class CustomUploadFileImpl implements CustomUploadFile {
        private final String name;
        private final byte[] bytes;

        public CustomUploadFileImpl(String name, byte[] bytes) {
            this.name = name;
            this.bytes = bytes;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public byte[] bytes() {
            return bytes;
        }
    }

    public static class CustomUploadMultipart extends ForestMultipart<CustomUploadFile, CustomUploadMultipart> {
        private CustomUploadFile data;

        @Override
        public CustomUploadMultipart setData(CustomUploadFile data) {
            this.data = data;
            return this;
        }

        @Override
        public String getOriginalFileName() {
            return data != null ? data.name() : fileName;
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(data.bytes());
        }

        @Override
        public long getSize() {
            return data.bytes().length;
        }

        @Override
        public boolean isFile() {
            return false;
        }

        @Override
        public boolean isRepeatable() {
            return true;
        }

        @Override
        public File getFile() {
            return null;
        }
    }

    public static class PassThroughBinaryEncoder implements ForestEncoder {
        @Override
        public byte[] encodeRequestBody(ForestBody body, Charset charset, ConvertOptions options) {
            return body.get(0).getByteArray();
        }
    }

    public interface UploadApi {
        @Post(url = "http://127.0.0.1:${port}/upload-list")
        String uploadList(@Var("port") int port, @DataFile("files") List<CustomUploadFile> files);

        @Post(url = "http://127.0.0.1:${port}/upload-array")
        String uploadArray(@Var("port") int port, @DataFile("files") CustomUploadFile[] files);

        @Post(url = "http://127.0.0.1:${port}/upload-map")
        String uploadMap(@Var("port") int port, @DataFile("file_${_key}") Map<String, CustomUploadFile> files);

        @Post(url = "http://127.0.0.1:${port}/upload-streams")
        String uploadStreams(@Var("port") int port, @DataFile(value = "streams", fileName = "s_${_index}.bin") List<InputStream> streams);

        @Post(url = "http://127.0.0.1:${port}/upload-boxed")
        String uploadBoxedBytes(@Var("port") int port, @DataFile(value = "boxed", fileName = "boxed.bin") Byte[] bytes);

        @Post(url = "http://127.0.0.1:${port}/upload-multipart-param",
                contentType = "multipart/form-data; charset=UTF-8; custom-param=foo")
        String uploadMultipartWithExtraParams(@Var("port") int port,
                                              @DataFile("file") File file,
                                              @Body("title") String title);

        @Post(url = "http://127.0.0.1:${port}/upload-mixed",
                contentType = "multipart/mixed")
        String uploadMultipartMixed(@Var("port") int port,
                                    @DataFile("file") File file,
                                    @Body("note") String note);

        @Post(url = "http://127.0.0.1:${port}/upload-all-null",
                contentType = "multipart/form-data")
        String uploadAllNullFields(@Var("port") int port,
                                   @Body("a") String a,
                                   @Body("b") String b);

        @Post(url = "http://127.0.0.1:${port}/upload-octet",
                contentType = ContentType.APPLICATION_OCTET_STREAM,
                progressStep = 4096)
        String uploadOctetStreamWithDataFile(@Var("port") int port,
                                             @DataFile("file") File file,
                                             OnProgress onProgress);

        @Post(url = "http://127.0.0.1:${port}/upload-binary",
                contentType = ContentType.APPLICATION_OCTET_STREAM,
                progressStep = 4096)
        String uploadBinaryBody(@Var("port") int port,
                                @BinaryBody File file,
                                OnProgress onProgress);

        @Post(url = "http://127.0.0.1:${port}/upload-encoder",
                contentType = ContentType.APPLICATION_OCTET_STREAM,
                encoder = PassThroughBinaryEncoder.class,
                progressStep = 4096)
        String uploadWithCustomEncoder(@Var("port") int port,
                                       @BinaryBody byte[] data,
                                       OnProgress onProgress);

        @Post(url = "http://127.0.0.1:${port}/download-post",
                contentType = ContentType.APPLICATION_JSON,
                progressStep = 1024)
        @DownloadFile(dir = "${dir}", filename = "export.bin")
        File downloadViaPostJson(@Var("port") int port,
                                 @Var("dir") String dir,
                                 @Body Map<String, Object> query,
                                 OnProgress onProgress);
    }

    private static List<FileItem> parseMultipart(RecordedRequest recorded) throws Exception {
        final String ct = recorded.getHeader("Content-Type");
        final byte[] body = recorded.getBody().readByteArray();
        DiskFileItemFactory factory = new DiskFileItemFactory();
        ServletFileUpload upload = new ServletFileUpload(factory);
        return upload.parseRequest(new RequestContext() {
            @Override
            public String getCharacterEncoding() {
                return "UTF-8";
            }

            @Override
            public String getContentType() {
                return ct;
            }

            @Override
            public int getContentLength() {
                return body.length;
            }

            @Override
            public InputStream getInputStream() {
                return new ByteArrayInputStream(body);
            }
        });
    }

    @Test
    public void testMultipartFactoryAssignableNullSkipBoxedAndFileNameTypo() throws Exception {
        UploadApi api = configuration.createInstance(UploadApi.class);

        // 1) List<Interface> 含具体实现类与 null 元素
        server.enqueue(new MockResponse().setBody("ok"));
        List<CustomUploadFile> list = Arrays.<CustomUploadFile>asList(
                new CustomUploadFileImpl("a.txt", "alpha".getBytes(StandardCharsets.UTF_8)),
                null,
                new CustomUploadFileImpl("b.txt", "beta".getBytes(StandardCharsets.UTF_8))
        );
        assertThat(api.uploadList(server.getPort(), list)).isEqualTo("ok");
        List<FileItem> listItems = parseMultipart(server.takeRequest());
        assertThat(listItems).hasSize(2);
        assertThat(listItems.get(0).getName()).isEqualTo("a.txt");
        assertThat(listItems.get(0).getString("UTF-8")).isEqualTo("alpha");
        assertThat(listItems.get(1).getName()).isEqualTo("b.txt");
        assertThat(listItems.get(1).getString("UTF-8")).isEqualTo("beta");

        // 2) 数组首元素为 null + 具体实现类
        server.enqueue(new MockResponse().setBody("ok"));
        CustomUploadFile[] arr = new CustomUploadFile[]{
                null,
                new CustomUploadFileImpl("c.txt", "gamma".getBytes(StandardCharsets.UTF_8))
        };
        assertThat(api.uploadArray(server.getPort(), arr)).isEqualTo("ok");
        List<FileItem> arrItems = parseMultipart(server.takeRequest());
        assertThat(arrItems).hasSize(1);
        assertThat(arrItems.get(0).getName()).isEqualTo("c.txt");

        // 3) Map 含 null 值 + 具体实现类
        server.enqueue(new MockResponse().setBody("ok"));
        Map<String, CustomUploadFile> map = new LinkedHashMap<>();
        map.put("skip", null);
        map.put("one", new CustomUploadFileImpl("d.txt", "delta".getBytes(StandardCharsets.UTF_8)));
        assertThat(api.uploadMap(server.getPort(), map)).isEqualTo("ok");
        List<FileItem> mapItems = parseMultipart(server.takeRequest());
        assertThat(mapItems).hasSize(1);
        assertThat(mapItems.get(0).getFieldName()).isEqualTo("file_one");
        assertThat(mapItems.get(0).getName()).isEqualTo("d.txt");

        // 4) List<InputStream> 具体子类 ByteArrayInputStream + null 跳过
        server.enqueue(new MockResponse().setBody("ok"));
        List<InputStream> streams = Arrays.<InputStream>asList(
                null,
                new ByteArrayInputStream("stream-body".getBytes(StandardCharsets.UTF_8))
        );
        assertThat(api.uploadStreams(server.getPort(), streams)).isEqualTo("ok");
        List<FileItem> streamItems = parseMultipart(server.takeRequest());
        assertThat(streamItems).hasSize(1);
        assertThat(streamItems.get(0).getName()).isEqualTo("s_1.bin");
        assertThat(streamItems.get(0).getString("UTF-8")).isEqualTo("stream-body");

        // 5) Byte[] 正常拆箱与含 null 元素明确报错
        server.enqueue(new MockResponse().setBody("ok"));
        Byte[] boxed = new Byte[]{65, 66, 67};
        assertThat(api.uploadBoxedBytes(server.getPort(), boxed)).isEqualTo("ok");
        List<FileItem> boxedItems = parseMultipart(server.takeRequest());
        assertThat(boxedItems).hasSize(1);
        assertThat(boxedItems.get(0).getString("UTF-8")).isEqualTo("ABC");

        assertThatThrownBy(() -> api.uploadBoxedBytes(server.getPort(), new Byte[]{65, null}))
                .isInstanceOf(ForestRuntimeException.class)
                .hasMessageContaining("null");

        // 6) ForestMultipartFactory.create L104 修正：data 为 ForestMultipart 时填入 fileName 而非 name
        ForestMultipartFactory<ForestMultipart> factory = ForestMultipartFactory.createFactory(
                null, ForestMultipart.class, 0, null, null, null);
        ByteArrayMultipart existing = new ByteArrayMultipart().setData("x".getBytes(StandardCharsets.UTF_8));
        ForestMultipart<?, ?> wrapped = factory.create("fieldName", "real-file.txt", existing, null);
        assertThat(wrapped.getName()).isEqualTo("fieldName");
        assertThat(wrapped.getOriginalFileName()).isEqualTo("real-file.txt");
    }

    @Test
    public void testMultipartBoundaryParamsMixedEmptyAndAllNull() throws Exception {
        UploadApi api = configuration.createInstance(UploadApi.class);
        File file = temporaryFolder.newFile("sample.txt");
        Files.write(file.toPath(), "hello-boundary".getBytes(StandardCharsets.UTF_8));

        // 1) Content-Type 含 charset 与 custom-param 但无 boundary：两端线缆头均保留参数与合法 boundary
        server.enqueue(new MockResponse().setBody("ok"));
        assertThat(api.uploadMultipartWithExtraParams(server.getPort(), file, "greeting")).isEqualTo("ok");
        RecordedRequest req1 = server.takeRequest();
        String ct1 = req1.getHeader("Content-Type");
        assertThat(ct1).contains("multipart/form-data").contains("custom-param=foo").contains("boundary=");
        List<FileItem> items1 = parseMultipart(req1);
        assertThat(items1).hasSize(2);

        // 2) multipart/mixed 子类型双后端对称
        server.enqueue(new MockResponse().setBody("ok"));
        assertThat(api.uploadMultipartMixed(server.getPort(), file, "mixed-note")).isEqualTo("ok");
        RecordedRequest req2 = server.takeRequest();
        assertThat(req2.getHeader("Content-Type")).startsWith("multipart/mixed").contains("boundary=");
        List<FileItem> items2 = parseMultipart(req2);
        assertThat(items2).hasSize(2);

        // 3) bodyType=MULTIPART 无显式 Content-Type 头 + 纯文本字段（HttpClient 不抛异常、双后端有效）
        server.enqueue(new MockResponse().setBody("ok"));
        ForestRequest<?> progReq = configuration.post("http://127.0.0.1:" + server.getPort() + "/prog-mp")
                .bodyType(ForestDataType.MULTIPART)
                .addBody("k1", "v1");
        assertThat(progReq.executeAsString()).isEqualTo("ok");
        RecordedRequest req3 = server.takeRequest();
        assertThat(req3.getHeader("Content-Type")).startsWith("multipart/form-data").contains("boundary=");
        assertThat(progReq.getBoundary()).isNotBlank();
        List<FileItem> items3 = parseMultipart(req3);
        assertThat(items3).hasSize(1);
        assertThat(items3.get(0).getFieldName()).isEqualTo("k1");
        assertThat(items3.get(0).getString("UTF-8")).isEqualTo("v1");

        // 4) 全 null multipart 字段不触发 OkHttp IllegalStateException
        server.enqueue(new MockResponse().setBody("ok"));
        assertThat(api.uploadAllNullFields(server.getPort(), null, null)).isEqualTo("ok");
        RecordedRequest req4 = server.takeRequest();
        assertThat(req4.getHeader("Content-Type")).contains("multipart/form-data").contains("boundary=");

        // 5) 空 @DataFile List 仍写出带 boundary 终止符的合法 multipart 请求体
        server.enqueue(new MockResponse().setBody("ok"));
        assertThat(api.uploadList(server.getPort(), Collections.<CustomUploadFile>emptyList())).isEqualTo("ok");
        RecordedRequest req5 = server.takeRequest();
        assertThat(req5.getHeader("Content-Type")).contains("multipart/form-data").contains("boundary=");
        assertThat(req5.getBodySize()).isGreaterThan(0);

        // 6) 带引号 boundary="abc-123"、boundary="abc=123"、空 boundary= 与 CRLF 注入拒绝
        ForestRequest<?> rQuote = configuration.post("http://127.0.0.1:" + server.getPort() + "/q1")
                .contentType("multipart/form-data; boundary=\"abc-123\"")
                .addBody("a", "1");
        assertThat(rQuote.getBoundary()).isEqualTo("abc-123");
        server.enqueue(new MockResponse().setBody("ok"));
        assertThat(rQuote.executeAsString()).isEqualTo("ok");
        RecordedRequest req6 = server.takeRequest();
        assertThat(req6.getHeader("Content-Type")).containsAnyOf("boundary=abc-123", "boundary=\"abc-123\"");
        assertThat(parseMultipart(req6)).hasSize(1);

        ForestRequest<?> rEq = configuration.post("http://127.0.0.1:" + server.getPort() + "/q2")
                .contentType("multipart/form-data; boundary=\"abc=123\"")
                .addBody("a", "1");
        assertThat(rEq.getBoundary()).isEqualTo("abc=123");
        rEq.setBoundary("abc=456");
        assertThat(rEq.getContentType()).contains("boundary=\"abc=456\"");
        assertThat(rEq.getBoundary()).isEqualTo("abc=456");
        server.enqueue(new MockResponse().setBody("ok"));
        assertThat(rEq.executeAsString()).isEqualTo("ok");
        RecordedRequest req7 = server.takeRequest();
        assertThat(parseMultipart(req7)).hasSize(1);

        ForestRequest<?> rEmptyBoundary = configuration.post("http://127.0.0.1:" + server.getPort() + "/q3")
                .contentType("multipart/form-data; charset=UTF-8; boundary=");
        String generated = rEmptyBoundary.getBoundary();
        assertThat(generated).isNotBlank();
        assertThat(rEmptyBoundary.getContentType()).contains("charset=UTF-8").contains("boundary=" + generated);

        assertThatThrownBy(() -> rEmptyBoundary.setBoundary("bad\r\nX-Inject: 1"))
                .isInstanceOf(ForestRuntimeException.class);
    }

    @Test
    public void testBinaryUploadProgressZeroByteNonPositiveStepAndResponseIsolation() throws Exception {
        UploadApi api = configuration.createInstance(UploadApi.class);
        byte[] payload = new byte[24 * 1024];
        Arrays.fill(payload, (byte) 'Z');
        File bigFile = temporaryFolder.newFile("big.bin");
        Files.write(bigFile.toPath(), payload);

        // 1) @DataFile + application/octet-stream 增量回调，且空 200 响应不覆盖为 0/0
        server.enqueue(new MockResponse().setResponseCode(200).setBody(""));
        List<long[]> events = new ArrayList<>();
        List<Boolean> doneFlags = new ArrayList<>();
        api.uploadOctetStreamWithDataFile(server.getPort(), bigFile, progress -> {
            events.add(new long[]{progress.getCurrentBytes(), progress.getTotalBytes()});
            doneFlags.add(progress.isDone());
        });
        RecordedRequest req1 = server.takeRequest();
        assertThat(req1.getBody().readByteArray()).isEqualTo(payload);
        assertThat(events.size()).isGreaterThan(1);
        assertThat(doneFlags.get(doneFlags.size() - 1)).isTrue();
        assertThat(events.get(events.size() - 1)).containsExactly(payload.length, payload.length);
        // 确认没有任何响应侧 0/0 回调
        for (long[] pair : events) {
            assertThat(pair[1]).isEqualTo(payload.length);
        }

        // 2) @BinaryBody File + 小 JSON 响应也不覆盖上传进度
        server.enqueue(new MockResponse().setResponseCode(200).setBody("{\"status\":\"ok\"}"));
        List<long[]> events2 = new ArrayList<>();
        api.uploadBinaryBody(server.getPort(), bigFile, progress ->
                events2.add(new long[]{progress.getCurrentBytes(), progress.getTotalBytes()}));
        server.takeRequest();
        assertThat(events2).isNotEmpty();
        assertThat(events2.get(events2.size() - 1)).containsExactly(payload.length, payload.length);

        // 3) 自定义 ForestEncoder + 二进制上传同样走 8 参 setBinaryBody 上报进度
        server.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));
        List<long[]> events3 = new ArrayList<>();
        api.uploadWithCustomEncoder(server.getPort(), payload, progress ->
                events3.add(new long[]{progress.getCurrentBytes(), progress.getTotalBytes()}));
        server.takeRequest();
        assertThat(events3.get(events3.size() - 1)).containsExactly(payload.length, payload.length);

        // 4) 0 字节二进制上传 + progressStep <= 0 不死循环且触发一次 done=true
        server.enqueue(new MockResponse().setResponseCode(200).setBody(""));
        List<ForestProgress> zeroEvents = new ArrayList<>();
        configuration.post("http://127.0.0.1:" + server.getPort() + "/zero")
                .contentType(ContentType.APPLICATION_OCTET_STREAM)
                .addBody(new byte[0])
                .setProgressStep(0)
                .onProgress(zeroEvents::add)
                .executeAsString();
        server.takeRequest();
        assertThat(zeroEvents).hasSize(1);
        assertThat(zeroEvents.get(0).isDone()).isTrue();
        assertThat(zeroEvents.get(0).getTotalBytes()).isEqualTo(0L);
        assertThat(zeroEvents.get(0).getRate()).isEqualTo(1.0D);

        // 5) @DownloadFile POST JSON 不触发误报上传进度，仅上报下载进度
        byte[] downloadBytes = new byte[12 * 1024];
        Arrays.fill(downloadBytes, (byte) 'D');
        server.enqueue(new MockResponse().setBody(new okio.Buffer().write(downloadBytes)));
        List<long[]> dlEvents = new ArrayList<>();
        File downloaded = api.downloadViaPostJson(
                server.getPort(),
                temporaryFolder.getRoot().getAbsolutePath(),
                Collections.<String, Object>singletonMap("key", "value"),
                progress -> dlEvents.add(new long[]{progress.getCurrentBytes(), progress.getTotalBytes()}));
        server.takeRequest();
        assertThat(downloaded).exists();
        assertThat(Files.readAllBytes(downloaded.toPath())).isEqualTo(downloadBytes);
        assertThat(dlEvents).isNotEmpty();
        for (long[] pair : dlEvents) {
            assertThat(pair[1]).isEqualTo(downloadBytes.length);
        }

        // 6) 上传请求 clone 后复用为普通 GET 下载，uploadProgressEnabled 已复位，响应进度正常上报
        server.enqueue(new MockResponse().setBody("ok"));
        ForestRequest<?> uploadReq = configuration.post("http://127.0.0.1:" + server.getPort() + "/u")
                .contentType(ContentType.APPLICATION_OCTET_STREAM)
                .addBody(payload)
                .setProgressStep(4096);
        uploadReq.executeAsString();
        server.takeRequest();
        assertThat(uploadReq.isUploadProgressEnabled()).isTrue();

        server.enqueue(new MockResponse().setBody(new okio.Buffer().write(downloadBytes)));
        List<long[]> reusedDlEvents = new ArrayList<>();
        ForestRequest<?> clonedGet = uploadReq.clone();
        clonedGet.body().clear();
        clonedGet.setType(com.dtflys.forest.http.ForestRequestType.GET);
        clonedGet.setContentType(null);
        clonedGet.setProgressStep(4096);
        clonedGet.onProgress(p -> reusedDlEvents.add(new long[]{p.getCurrentBytes(), p.getTotalBytes()}));
        byte[] got = clonedGet.executeAsByteArray();
        server.takeRequest();
        assertThat(got).isEqualTo(downloadBytes);
        assertThat(clonedGet.isUploadProgressEnabled()).isFalse();
        assertThat(reusedDlEvents).isNotEmpty();
        assertThat(reusedDlEvents.get(reusedDlEvents.size() - 1)).containsExactly(downloadBytes.length, downloadBytes.length);
    }

    @Test
    public void testProgressNotDoneOnWriteFailureAndUnknownLengthStreamCompletion() throws Exception {
        // 1) 写入或 flush 失败时绝不发送 done=true
        ForestRequest<?> dummyReq = configuration.post("http://127.0.0.1:" + server.getPort() + "/fail").setProgressStep(1024);
        List<Boolean> okDoneFlags = new ArrayList<>();
        LifeCycleHandler handler = Mockito.mock(LifeCycleHandler.class);
        Mockito.doAnswer(inv -> {
            ForestProgress p = inv.getArgument(1);
            okDoneFlags.add(p.isDone());
            return null;
        }).when(handler).handleProgress(Mockito.any(), Mockito.any());

        byte[] data = new byte[10 * 1024];
        OkHttpProgressBinaryBody okBody = new OkHttpProgressBinaryBody(
                dummyReq, data, MediaType.parse("application/octet-stream"), handler);
        OutputStream failingOut = new OutputStream() {
            private int count = 0;

            @Override
            public void write(int b) throws IOException {
                if (++count > 4096) {
                    throw new IOException("simulated write failure");
                }
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                count += len;
                if (count > 4096) {
                    throw new IOException("simulated write failure");
                }
            }
        };
        assertThatThrownBy(() -> {
            BufferedSink sink = Okio.buffer(Okio.sink(failingOut));
            okBody.writeTo(sink);
        }).isInstanceOf(IOException.class);
        assertThat(okDoneFlags).doesNotContain(Boolean.TRUE);

        // 2) 未知长度 InputStreamMultipart（getSize() == -1）双后端写完 flush 后触发 done=true
        byte[] streamData = new byte[16 * 1024];
        Arrays.fill(streamData, (byte) 'S');
        server.enqueue(new MockResponse().setBody("ok"));
        List<long[]> unknownLenEvents = new ArrayList<>();
        List<Boolean> unknownDone = new ArrayList<>();
        configuration.post("http://127.0.0.1:" + server.getPort() + "/stream-progress")
                .setProgressStep(4096)
                .addFile("file", new ByteArrayInputStream(streamData), "stream.bin")
                .onProgress(p -> {
                    unknownLenEvents.add(new long[]{p.getCurrentBytes(), p.getTotalBytes()});
                    unknownDone.add(p.isDone());
                })
                .executeAsString();
        server.takeRequest();
        assertThat(unknownLenEvents).isNotEmpty();
        assertThat(unknownDone.get(unknownDone.size() - 1)).isTrue();
        assertThat(unknownLenEvents.get(unknownLenEvents.size() - 1)[0]).isEqualTo(streamData.length);
        assertThat(unknownLenEvents.get(unknownLenEvents.size() - 1)[1]).isEqualTo(-1L);

        // 3) 一次性 InputStreamMultipart 重试拦截：首次失败后不重发（服务端仅收到 1 次请求）
        server.enqueue(new MockResponse().setResponseCode(500).setBody("err"));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("should-not-hit"));
        ForestRequest<?> retryOneShotReq = configuration.post("http://127.0.0.1:" + server.getPort() + "/oneshot-retry")
                .maxRetryCount(2)
                .maxRetryInterval(10)
                .addFile("file", new ByteArrayInputStream("once-only".getBytes(StandardCharsets.UTF_8)), "once.bin");
        assertThat(server.getRequestCount()).isEqualTo(1); // 上一步刚发过 1 次
        try {
            retryOneShotReq.executeAsString();
        } catch (Throwable ignored) {
        }
        assertThat(retryOneShotReq.isOneShotBodyConsumed()).isTrue();
        // 仅新增 1 次请求，未进行第 2 次重试
        assertThat(server.getRequestCount()).isEqualTo(2);
    }

    @Test
    public void testOkHttpLoggingTextValuesTruncationAndNoSideEffects() throws Exception {
        // 1) 验证 OkHttpMultipartBody / OkHttpOneShotMultipartBody 透传 isOneShot()
        ForestRequest<?> req = configuration.post("http://127.0.0.1:" + server.getPort() + "/log");
        OkHttpStreamingBody streaming = new OkHttpStreamingBody(
                MediaType.parse("application/octet-stream"),
                new ByteArrayInputStream("abc".getBytes(StandardCharsets.UTF_8)),
                3L,
                req,
                false);
        OkHttpMultipartBody mpBody = new OkHttpMultipartBody(req, streaming, null);
        assertThat(mpBody.isOneShot()).isTrue();
        MultipartBody innerMp = new MultipartBody.Builder("b-1")
                .setType(MultipartBody.FORM)
                .addPart(MultipartBody.Part.createFormData("textField", null,
                        new OkHttpTextPartBody("hello-val", MediaType.parse("text/plain"))))
                .addPart(MultipartBody.Part.createFormData("file", "a.bin", mpBody))
                .build();
        OkHttpOneShotMultipartBody wrappedMp = new OkHttpOneShotMultipartBody(innerMp);
        assertThat(wrappedMp.isOneShot()).isTrue();

        // 日志读取不应消费 streaming，且正常输出文本字段 value 与文件 length
        String logStr = new OkHttp3LogBodyMessage(wrappedMp).getBodyString();
        assertThat(logStr).contains("name=\"textField\"").contains("value=\"hello-val\"");
        assertThat(logStr).contains("name=\"file\"").contains("length=3").doesNotContain("value=\"abc\"");

        // 确认 streaming 尚未被消费（仍可完整读出 1 次，第 2 次抛 IOException）
        ByteArrayOutputStream sinkOut = new ByteArrayOutputStream();
        BufferedSink sink = Okio.buffer(Okio.sink(sinkOut));
        streaming.writeTo(sink);
        assertThat(sinkOut.toString("UTF-8")).isEqualTo("abc");
        assertThatThrownBy(() -> streaming.writeTo(Okio.buffer(Okio.sink(new ByteArrayOutputStream()))))
                .isInstanceOf(IOException.class);

        // 2) 超 64 KiB 文本字段截断 + 未知自定义 RequestBody 不调用 writeTo()
        StringBuilder huge = new StringBuilder();
        for (int i = 0; i < 70 * 1024; i++) {
            huge.append('A');
        }
        AtomicInteger unknownWriteCalls = new AtomicInteger(0);
        RequestBody unknownPart = new RequestBody() {
            @Override
            public MediaType contentType() {
                return null;
            }

            @Override
            public long contentLength() {
                return 10;
            }

            @Override
            public void writeTo(BufferedSink s) {
                unknownWriteCalls.incrementAndGet();
            }
        };
        MultipartBody mp2 = new MultipartBody.Builder("b-2")
                .setType(MultipartBody.FORM)
                .addPart(MultipartBody.Part.createFormData("huge", null,
                        new OkHttpTextPartBody(huge.toString(), MediaType.parse("text/plain"))))
                .addPart(MultipartBody.Part.createFormData("custom", null, unknownPart))
                .build();
        String logStr2 = new OkHttp3LogBodyMessage(mp2).getBodyString();
        assertThat(logStr2).contains("...(truncated)");
        assertThat(unknownWriteCalls.get()).isEqualTo(0);

        // 3) 顶层 OkHttpProgressBinaryBody 打日志不触发 writeTo / OnProgress
        AtomicInteger progressCalls = new AtomicInteger(0);
        LifeCycleHandler handler = Mockito.mock(LifeCycleHandler.class);
        Mockito.doAnswer(inv -> {
            progressCalls.incrementAndGet();
            return null;
        }).when(handler).handleProgress(Mockito.any(), Mockito.any());
        OkHttpProgressBinaryBody binBody = new OkHttpProgressBinaryBody(
                req, "secret-bytes".getBytes(StandardCharsets.UTF_8), MediaType.parse("text/plain"), handler);
        assertThat(new OkHttp3LogBodyMessage(binBody).getBodyString()).isEqualTo("[Binary length=12]");
        assertThat(progressCalls.get()).isEqualTo(0);

        // 4) 端到端双后端 multipart 日志均输出文本字段值
        server.enqueue(new MockResponse().setBody("ok"));
        ForestLogger logger = Mockito.mock(ForestLogger.class);
        DefaultLogHandler logHandler = new DefaultLogHandler(logger);
        configuration.post("http://127.0.0.1:" + server.getPort() + "/log-e2e")
                .contentType(ContentType.MULTIPART_FORM_DATA)
                .addBody("username", "alice")
                .logHandler(logHandler)
                .logEnabled(true)
                .logRequest(true)
                .logRequestBody(true)
                .executeAsString();
        server.takeRequest();
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        Mockito.verify(logger, Mockito.atLeastOnce()).info(captor.capture());
        String allLogs = String.join("\n", captor.getAllValues());
        assertThat(allLogs).contains("value=\"alice\"");
    }
}
