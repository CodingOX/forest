package com.dtflys.forest.test;

import com.dtflys.forest.Forest;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.http.ForestURL;
import com.dtflys.forest.lifecycles.file.DownloadLifeCycle;
import com.dtflys.forest.utils.ForestCache;
import com.dtflys.forest.utils.TypeReference;
import com.dtflys.forest.utils.URLUtils;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.apache.commons.io.IOUtils;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * v1.8.1 安全漏洞与高频 Bug 专项回归测试
 */
public class TestRelease181Fixes {

    @Rule
    public MockWebServer server = new MockWebServer();

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    /**
     * #267: 校验路径穿越文件名必须被拦截
     */
    @Test
    public void testDownloadResolveSafeTargetFileBlocksTraversal() throws Exception {
        File downloadDir = temporaryFolder.newFolder("downloads");

        // 远端响应头中的路径穿越 / 绝对路径 / 路径分隔符全部拒绝
        assertThatThrownBy(() -> DownloadLifeCycle.resolveSafeTargetFile(downloadDir, "../../../pwned.txt", true))
                .isInstanceOf(ForestRuntimeException.class);
        assertThatThrownBy(() -> DownloadLifeCycle.resolveSafeTargetFile(downloadDir, "..\\..\\pwned.txt", true))
                .isInstanceOf(ForestRuntimeException.class);
        assertThatThrownBy(() -> DownloadLifeCycle.resolveSafeTargetFile(downloadDir, "/etc/passwd", true))
                .isInstanceOf(ForestRuntimeException.class);
        assertThatThrownBy(() -> DownloadLifeCycle.resolveSafeTargetFile(downloadDir, "sub/a.txt", true))
                .isInstanceOf(ForestRuntimeException.class);
        assertThatThrownBy(() -> DownloadLifeCycle.resolveSafeTargetFile(downloadDir, "..", true))
                .isInstanceOf(ForestRuntimeException.class);
        assertThatThrownBy(() -> DownloadLifeCycle.resolveSafeTargetFile(downloadDir, ".", true))
                .isInstanceOf(ForestRuntimeException.class);
        assertThatThrownBy(() -> DownloadLifeCycle.resolveSafeTargetFile(downloadDir, "a\0b.txt", true))
                .isInstanceOf(ForestRuntimeException.class);

        // 显式指定文件名时允许目录内子路径，但同样禁止逃逸目录
        assertThatThrownBy(() -> DownloadLifeCycle.resolveSafeTargetFile(downloadDir, "../escape.txt", false))
                .isInstanceOf(ForestRuntimeException.class);
        File explicitSubFile = DownloadLifeCycle.resolveSafeTargetFile(downloadDir, "sub/ok.txt", false);
        assertThat(explicitSubFile.toPath().normalize().startsWith(downloadDir.toPath().toAbsolutePath().normalize())).isTrue();

        // 正常远端文件名放行
        File safeFile = DownloadLifeCycle.resolveSafeTargetFile(downloadDir, "report.pdf", true);
        assertThat(safeFile.getParentFile().getCanonicalFile()).isEqualTo(downloadDir.getCanonicalFile());
        assertThat(safeFile.getName()).isEqualTo("report.pdf");
    }

    /**
     * #267: 端到端验证恶意 Content-Disposition 无法向下载目录外写文件，合法文件名正常下载
     */
    @Test
    public void testDownloadFileEndToEndPathTraversalProtection() throws Exception {
        File root = temporaryFolder.newFolder("e2e-root");
        File downloadDir = new File(root, "downloads");
        File escapedTarget = new File(root, "pwned.txt");

        // 1) execute(File.class) 直接抛出异常且绝不落盘
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Disposition", "attachment; filename=\"../pwned.txt\"")
                .setBody("MALICIOUS-CONTENT"));

        assertThatThrownBy(() -> Forest.get("http://localhost:" + server.getPort() + "/download")
                .setDownloadFile(downloadDir.getAbsolutePath(), "")
                .execute(File.class))
                .isInstanceOf(ForestRuntimeException.class);
        assertThat(escapedTarget).doesNotExist();

        // 2) execute(ForestResponse<File>) 捕获异常记录在 response.getException() 且同样绝不落盘
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Disposition", "attachment; filename=\"../pwned.txt\"")
                .setBody("MALICIOUS-CONTENT"));

        ForestResponse<File> blockedResponse = Forest.get("http://localhost:" + server.getPort() + "/download2")
                .setDownloadFile(downloadDir.getAbsolutePath(), "")
                .execute(new TypeReference<ForestResponse<File>>() {});
        assertThat(blockedResponse.getException()).isInstanceOf(ForestRuntimeException.class);
        assertThat(blockedResponse.getResult()).isNull();
        assertThat(escapedTarget).doesNotExist();

        // 正常文件名下载不受影响（同时验证大小写不敏感 FILENAME=）
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Disposition", "attachment; FILENAME=\"safe.txt\"")
                .setBody("HELLO-FOREST"));

        ForestResponse<File> okResponse = Forest.get("http://localhost:" + server.getPort() + "/download-ok")
                .setDownloadFile(downloadDir.getAbsolutePath(), "")
                .execute(new TypeReference<ForestResponse<File>>() {});
        File saved = okResponse.getResult();
        assertThat(saved).isNotNull().exists();
        assertThat(saved.getName()).isEqualTo("safe.txt");
        assertThat(new String(Files.readAllBytes(saved.toPath()), StandardCharsets.UTF_8)).isEqualTo("HELLO-FOREST");
    }

    /**
     * #248: 高并发解析超过 LRU 上限的 URL 模板时，不应出现 urlTemplate 为 null 导致的 NPE
     */
    @Test
    public void testConcurrentUrlTemplateParseAndCacheNoNpe() throws Exception {
        ForestConfiguration config = ForestConfiguration.createConfiguration();
        ForestCache<String, String> cache = new ForestCache<>(64);
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            List<CompletableFuture<Void>> futures = new ArrayList<>();
            for (int i = 0; i < 600; i++) {
                final int idx = i;
                futures.add(CompletableFuture.runAsync(() -> {
                    String url = "http://localhost:8080/api/items/" + (idx % 320);
                    ForestURL parsed = ForestURL.parse(config, url);
                    assertThat(parsed).isNotNull();
                    String val = cache.get("k-" + (idx % 128), () -> "v-" + idx);
                    assertThat(val).isNotNull();
                }, pool));
            }
            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).get(20, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * #236: 验证 307 / 308 重定向均能正确识别并保留原 POST 方法与请求体；无 Location 时不抛 NPE
     */
    @Test
    public void testHttp307And308RedirectPreservesMethodAndBody() throws Exception {
        String targetUrl = "http://localhost:" + server.getPort() + "/final";
        String payload = "{\"msg\":\"keep-body\"}";

        // 308 Permanent Redirect
        server.enqueue(new MockResponse().setResponseCode(308).addHeader("Location", targetUrl));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("OK-308"));

        String res308 = Forest.post("http://localhost:" + server.getPort() + "/old-308")
                .contentTypeJson()
                .addRawBody(payload)
                .setAutoRedirection(true)
                .executeAsString();
        assertThat(res308).isEqualTo("OK-308");

        RecordedRequest first308 = server.takeRequest(5, TimeUnit.SECONDS);
        RecordedRequest redirected308 = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(first308.getMethod()).isEqualTo("POST");
        assertThat(redirected308.getMethod()).isEqualTo("POST");
        assertThat(redirected308.getPath()).isEqualTo("/final");
        assertThat(redirected308.getBody().readUtf8()).isEqualTo(payload);

        // 307 Temporary Redirect
        server.enqueue(new MockResponse().setResponseCode(307).addHeader("Location", targetUrl));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("OK-307"));

        String res307 = Forest.post("http://localhost:" + server.getPort() + "/old-307")
                .contentTypeJson()
                .addRawBody(payload)
                .setAutoRedirection(true)
                .executeAsString();
        assertThat(res307).isEqualTo("OK-307");

        server.takeRequest(5, TimeUnit.SECONDS);
        RecordedRequest redirected307 = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(redirected307.getMethod()).isEqualTo("POST");
        assertThat(redirected307.getBody().readUtf8()).isEqualTo(payload);

        // 308 无 Location 头时不应 NPE，且双后端的字符串与流式读取均保持未提前关闭、无二次请求
        for (String backend : new String[]{"okhttp3", "httpclient"}) {
            ForestConfiguration conf = ForestConfiguration.createConfiguration();
            conf.setBackendName(backend);

            int reqBeforeStr = server.getRequestCount();
            server.enqueue(new MockResponse().setResponseCode(308).setBody("NO-LOCATION-STR-" + backend));
            ForestResponse<String> noLocRes = conf.get("http://localhost:" + server.getPort() + "/no-loc-str")
                    .setAutoRedirection(true)
                    .execute(new TypeReference<ForestResponse<String>>() {});
            assertThat(noLocRes.getStatusCode()).isEqualTo(308);
            assertThat(noLocRes.isRedirection()).isTrue();
            assertThat(noLocRes.readAsString()).isEqualTo("NO-LOCATION-STR-" + backend);
            assertThat(server.getRequestCount() - reqBeforeStr).isEqualTo(1);

            int reqBeforeStream = server.getRequestCount();
            server.enqueue(new MockResponse().setResponseCode(308).setBody("NO-LOCATION-STREAM-" + backend));
            ForestResponse<InputStream> noLocStreamRes = conf.get("http://localhost:" + server.getPort() + "/no-loc-stream")
                    .setAutoRedirection(true)
                    .execute(new TypeReference<ForestResponse<InputStream>>() {});
            try {
                assertThat(noLocStreamRes.getStatusCode()).isEqualTo(308);
                assertThat(noLocStreamRes.isRedirection()).isTrue();
                assertThat(noLocStreamRes.isClosed()).isFalse();
                try (InputStream in = noLocStreamRes.getInputStream()) {
                    assertThat(IOUtils.toString(in, StandardCharsets.UTF_8))
                            .isEqualTo("NO-LOCATION-STREAM-" + backend);
                }
            } finally {
                noLocStreamRes.close();
            }
            assertThat(server.getRequestCount() - reqBeforeStream).isEqualTo(1);
        }
    }

    /**
     * #230: URL Query 参数值中的 '+' 必须编码为 %2B，避免被服务端解码为空格
     */
    @Test
    public void testQueryValueEncodesPlusSign() {
        assertThat(URLUtils.queryValueEncode("name+age", "UTF-8")).isEqualTo("name%2Bage");
        ForestRequest<?> request = Forest.get("http://localhost:8080/abc")
                .addQuery("a", "name+age");
        assertThat(request.getQueryString()).isEqualTo("a=name%2Bage");
    }

    /**
     * #249: 编程式 addRawBody 发送空 JSON "{}" 及含模板符号原始文本时不触发占位符解析报错
     */
    @Test
    public void testAddRawBodySendsEmptyJsonWithoutTemplateParsing() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));
        String res = Forest.post("http://localhost:" + server.getPort() + "/raw-json")
                .contentTypeJson()
                .addRawBody("{}")
                .executeAsString();
        assertThat(res).isEqualTo("ok");
        RecordedRequest req1 = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(req1.getBody().readUtf8()).isEqualTo("{}");

        server.enqueue(new MockResponse().setResponseCode(200).setBody("ok2"));
        String rawTpl = "{\"expr\":\"${not_a_var}\",\"empty\":{}}";
        Forest.post("http://localhost:" + server.getPort() + "/raw-tpl")
                .contentTypeJson()
                .addRawBody(rawTpl)
                .executeAsString();
        RecordedRequest req2 = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(req2.getBody().readUtf8()).isEqualTo(rawTpl);
    }
}
