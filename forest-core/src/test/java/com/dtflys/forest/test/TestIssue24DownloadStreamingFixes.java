package com.dtflys.forest.test;

import com.dtflys.forest.annotation.Get;
import com.dtflys.forest.annotation.Var;
import com.dtflys.forest.backend.httpclient.response.HttpclientEntity;
import com.dtflys.forest.backend.httpclient.response.HttpclientForestResponse;
import com.dtflys.forest.callback.OnProgress;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.exceptions.ForestHandlerException;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.extensions.DownloadFile;
import com.dtflys.forest.handler.LifeCycleHandler;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.interceptor.Interceptor;
import com.dtflys.forest.reflection.MethodLifeCycleHandler;
import com.dtflys.forest.utils.ForestProgress;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okio.Buffer;
import org.apache.commons.io.IOUtils;
import org.apache.http.HttpEntity;
import org.apache.http.ProtocolVersion;
import org.apache.http.entity.InputStreamEntity;
import org.apache.http.message.BasicHttpResponse;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #24 离线回归测试：
 * 覆盖 HttpClient 流式下载（零全量缓冲）、available()==0 流复用、提前 EOF 保护已有文件、
 * 空文件进度非 NaN、双后端非正 progressStep 防死循环、下载返回 InputStream 响应关闭、
 * 下载后转换失败保留文件、以及单连接池下下载错误路径不泄漏连接。
 */
public class TestIssue24DownloadStreamingFixes {

    @Rule
    public MockWebServer server = new MockWebServer();

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    public static class StrictNumericDto {
        private int count;

        public int getCount() {
            return count;
        }

        public void setCount(int count) {
            this.count = count;
        }
    }

    public interface DownloadRegressionClient {
        @Get("http://localhost:{port}/file")
        @DownloadFile(dir = "{dir}", filename = "{name}")
        File downloadFile(@Var("port") int port, @Var("dir") String dir, @Var("name") String name, OnProgress onProgress);

        @Get("http://localhost:{port}/file")
        @DownloadFile(dir = "{dir}", filename = "{name}")
        File downloadFileNoProgress(@Var("port") int port, @Var("dir") String dir, @Var("name") String name);

        @Get("http://localhost:{port}/file")
        @DownloadFile(dir = "{dir}", filename = "{name}")
        ForestResponse<InputStream> downloadAsInputStreamResponse(@Var("port") int port, @Var("dir") String dir, @Var("name") String name);

        @Get("http://localhost:{port}/file")
        @DownloadFile(dir = "{dir}", filename = "{name}")
        ForestResponse<StrictNumericDto> downloadAndConvertDto(@Var("port") int port, @Var("dir") String dir, @Var("name") String name);

        @Get("http://localhost:{port}/remote")
        @DownloadFile(dir = "{dir}")
        File downloadWithRemoteName(@Var("port") int port, @Var("dir") String dir);
    }

    /**
     * P2-04 + #I6NLW6 / #I9KC59: 使用可观测读取字节数的底层流证明 HttpclientEntity.getContent()
     * 真正按需流式读取（返回时不预读、部分读取不触发全量读取、提前 close 不发 done=true）
     */
    @Test
    public void testHttpclientEntityTrulyStreamsWithoutEagerBuffering() throws Exception {
        final int totalSize = 64 * 1024;
        final AtomicLong underlyingBytesRead = new AtomicLong(0);
        InputStream observableStream = new InputStream() {
            private int remaining = totalSize;

            @Override
            public int read() {
                if (remaining <= 0) {
                    return -1;
                }
                remaining--;
                underlyingBytesRead.incrementAndGet();
                return 'X';
            }

            @Override
            public int read(byte[] b, int off, int len) {
                if (remaining <= 0) {
                    return -1;
                }
                int toRead = Math.min(len, remaining);
                Arrays.fill(b, off, off + toRead, (byte) 'X');
                remaining -= toRead;
                underlyingBytesRead.addAndGet(toRead);
                return toRead;
            }
        };

        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        List<ForestProgress> events = new ArrayList<>();
        ForestRequest<?> request = conf.get("http://localhost:8080/big.bin")
                .setDownloadFile(true)
                .setProgressStep(4096)
                .onProgress(events::add);
        LifeCycleHandler lcHandler = new MethodLifeCycleHandler<>(File.class, File.class);
        HttpEntity rawEntity = new InputStreamEntity(observableStream, totalSize);
        HttpclientEntity entity = new HttpclientEntity(request, rawEntity, lcHandler);

        // 1) getContent() 返回时尚未读取任何字节（彻底杜绝旧版全量读入 ByteArrayOutputStream）
        InputStream contentStream = entity.getContent();
        assertThat(underlyingBytesRead.get()).isEqualTo(0L);
        assertThat(events).isEmpty();

        // 2) 仅读取前 4096 字节：底层也只读 4096 字节，且仅触发中间进度
        byte[] buf = new byte[4096];
        int n = contentStream.read(buf);
        assertThat(n).isEqualTo(4096);
        assertThat(underlyingBytesRead.get()).isEqualTo(4096L);
        assertThat(events).isNotEmpty();
        assertThat(events.get(events.size() - 1).isDone()).isFalse();

        // 3) 提前关闭：不得触发 done=true，也不触发后续读取
        contentStream.close();
        assertThat(underlyingBytesRead.get()).isEqualTo(4096L);
        assertThat(events.stream().anyMatch(ForestProgress::isDone)).isFalse();
    }

    /**
     * P1-07: 验证底层网络流 available() 恒为 0 时，多次调用 HttpclientForestResponse.getInputStream()
     * 不会丢弃流状态或重新调用 entity.getContent()
     */
    @Test
    public void testGetInputStreamDoesNotResetWhenAvailableIsZero() throws Exception {
        byte[] payload = "stream-with-zero-available".getBytes(StandardCharsets.UTF_8);
        AtomicInteger getContentCalls = new AtomicInteger(0);
        InputStream zeroAvailableStream = new ByteArrayInputStream(payload) {
            @Override
            public int available() {
                return 0;
            }
        };
        HttpEntity streamingEntity = new InputStreamEntity(zeroAvailableStream, payload.length) {
            @Override
            public InputStream getContent() throws IOException {
                getContentCalls.incrementAndGet();
                return super.getContent();
            }
        };
        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        ForestRequest<?> req = conf.get("http://localhost:8080/stream").setDownloadFile(true);
        BasicHttpResponse httpResp = new BasicHttpResponse(new ProtocolVersion("HTTP", 1, 1), 200, "OK");
        httpResp.setEntity(streamingEntity);
        HttpclientForestResponse forestResponse = new HttpclientForestResponse(req, httpResp, streamingEntity, new Date(), new Date()) {
        };

        InputStream s1 = forestResponse.getInputStream();
        byte[] firstHalf = new byte[6];
        assertThat(s1.read(firstHalf)).isEqualTo(6);
        assertThat(new String(firstHalf, StandardCharsets.UTF_8)).isEqualTo("stream");

        // 第二次获取时 available() 仍为 0，必须返回同一个流实例并从第 7 字节继续读
        InputStream s2 = forestResponse.getInputStream();
        assertThat(s2).isSameAs(s1);
        assertThat(getContentCalls.get()).isEqualTo(1);
        byte[] rest = IOUtils.toByteArray(s2);
        assertThat(new String(rest, StandardCharsets.UTF_8)).isEqualTo("-with-zero-available");
        forestResponse.close();
    }

    /**
     * P1-08 + P1-09 + P0-04: 验证双后端大文件多块流式下载、真 chunked 未知长度下载、
     * 空文件（rate == 1.0 非 NaN，done 仅一次）与非正 progressStep(0 / -1) 不死循环
     */
    @Test(timeout = 20000)
    public void testDualBackendStreamingChunkedEmptyFileAndNonPositiveProgressStep() throws Exception {
        byte[] largePayload = new byte[128 * 1024 + 37];
        for (int i = 0; i < largePayload.length; i++) {
            largePayload[i] = (byte) (i % 251);
        }

        for (String backend : new String[]{"httpclient", "okhttp3"}) {
            ForestConfiguration conf = ForestConfiguration.createConfiguration();
            conf.setBackendName(backend);
            DownloadRegressionClient client = conf.createInstance(DownloadRegressionClient.class);
            File dir = temporaryFolder.newFolder("dl-" + backend);

            // 1) 已知 Content-Length 多块下载：字节一致且 done=true 精确触发 1 次
            server.enqueue(new MockResponse().setBody(new Buffer().write(largePayload)));
            AtomicInteger doneCount = new AtomicInteger(0);
            List<Double> rates = new ArrayList<>();
            File saved = client.downloadFile(server.getPort(), dir.getAbsolutePath(), "large.bin", progress -> {
                rates.add(progress.getRate());
                if (progress.isDone()) {
                    doneCount.incrementAndGet();
                }
            });
            assertThat(Files.readAllBytes(saved.toPath())).isEqualTo(largePayload);
            assertThat(doneCount.get()).as("done count backend=" + backend).isEqualTo(1);
            assertThat(rates.get(rates.size() - 1)).isEqualTo(1.0D);

            // 2) 真 Transfer-Encoding: chunked（未知长度）：正常流式落盘
            server.enqueue(new MockResponse().setChunkedBody(new Buffer().write(largePayload), 4096));
            File chunkedFile = client.downloadFileNoProgress(server.getPort(), dir.getAbsolutePath(), "chunked.bin");
            assertThat(Files.readAllBytes(chunkedFile.toPath())).isEqualTo(largePayload);

            // 3) 空文件（Content-Length: 0）：done 触发 1 次且 rate == 1.0（非 NaN）
            server.enqueue(new MockResponse().setBody(""));
            AtomicInteger emptyDone = new AtomicInteger(0);
            List<Double> emptyRates = new ArrayList<>();
            File emptyFile = client.downloadFile(server.getPort(), dir.getAbsolutePath(), "empty.bin", progress -> {
                emptyRates.add(progress.getRate());
                if (progress.isDone()) {
                    emptyDone.incrementAndGet();
                }
            });
            assertThat(emptyFile.length()).isEqualTo(0L);
            assertThat(emptyDone.get()).as("empty file done count backend=" + backend).isEqualTo(1);
            assertThat(emptyRates).allSatisfy(r -> assertThat(Double.isNaN(r)).isFalse());
            assertThat(emptyRates.get(emptyRates.size() - 1)).isEqualTo(1.0D);

            // 4) progressStep = 0 与 -1 均不得死循环
            for (long badStep : new long[]{0L, -1L}) {
                server.enqueue(new MockResponse().setBody(new Buffer().write(largePayload)));
                AtomicInteger badStepDone = new AtomicInteger(0);
                File stepFile = conf.get("http://localhost:" + server.getPort() + "/bad-step")
                        .setProgressStep(badStep)
                        .setDownloadFile(dir.getAbsolutePath(), "step-" + badStep + ".bin")
                        .onProgress(progress -> {
                            if (progress.isDone()) {
                                badStepDone.incrementAndGet();
                            }
                        })
                        .execute(File.class);
                assertThat(Files.readAllBytes(stepFile.toPath())).isEqualTo(largePayload);
                assertThat(badStepDone.get()).as("badStep=" + badStep + " backend=" + backend).isEqualTo(1);
            }
        }
    }

    /**
     * R2-P0-03 + P1-08 + P1-11: 受控流已知长度 10KB 但在 4KB 处正常返回 EOF（有/无 OnProgress 均验证）：
     * 下载必须失败（EOFException）、已有目标文件内容不被覆盖、不残留 .tmp 文件、且不发 done=true
     */
    @Test
    public void testPrematureEofRejectsTruncatedFileAndPreservesExistingTarget() throws Exception {
        File dir = temporaryFolder.newFolder("trunc-test");
        File existingTarget = new File(dir, "important.dat");
        byte[] originalContent = "ORIGINAL-GOOD-CONTENT".getBytes(StandardCharsets.UTF_8);
        Files.write(existingTarget.toPath(), originalContent);

        for (boolean withProgress : new boolean[]{true, false}) {
            ForestConfiguration conf = ForestConfiguration.createConfiguration();
            AtomicInteger doneCount = new AtomicInteger(0);
            ForestRequest<?> request = conf.get("http://localhost:8080/trunc")
                    .setDownloadFile(true);
            if (withProgress) {
                request.setProgressStep(1024).onProgress(p -> {
                    if (p.isDone()) {
                        doneCount.incrementAndGet();
                    }
                });
            }
            MethodLifeCycleHandler<File> lcHandler = new MethodLifeCycleHandler<>(File.class, File.class);
            request.setLifeCycleHandler(lcHandler);

            byte[] truncatedBytes = new byte[4096];
            Arrays.fill(truncatedBytes, (byte) 'T');
            // 声明 10240 字节但实际仅返回 4096 字节后正常返回 -1
            HttpEntity truncatedEntity = new InputStreamEntity(new ByteArrayInputStream(truncatedBytes), 10240L);
            HttpclientEntity wrappedEntity = new HttpclientEntity(request, truncatedEntity, lcHandler);
            BasicHttpResponse httpResp = new BasicHttpResponse(new ProtocolVersion("HTTP", 1, 1), 200, "OK");
            httpResp.setEntity(wrappedEntity);
            HttpclientForestResponse response = new HttpclientForestResponse(request, httpResp, wrappedEntity, new Date(), new Date()) {
            };

            com.dtflys.forest.lifecycles.file.DownloadLifeCycle lifeCycle = new com.dtflys.forest.lifecycles.file.DownloadLifeCycle();
            request.addInterceptorAttribute(com.dtflys.forest.lifecycles.file.DownloadLifeCycle.class, "dir", dir.getAbsolutePath());
            request.addInterceptorAttribute(com.dtflys.forest.lifecycles.file.DownloadLifeCycle.class, "filename", "important.dat");
            request.addInterceptorAttribute(com.dtflys.forest.lifecycles.file.DownloadLifeCycle.class, "__resultType", File.class);

            assertThatThrownBy(() -> lifeCycle.onSuccess(null, request, response))
                    .isInstanceOf(ForestRuntimeException.class)
                    .hasCauseInstanceOf(EOFException.class);

            // 已有目标文件完好无损
            assertThat(Files.readAllBytes(existingTarget.toPath())).isEqualTo(originalContent);
            // 目录下无任何 .tmp 残文件
            File[] residualTmp = dir.listFiles((d, name) -> name.endsWith(".tmp"));
            assertThat(residualTmp).isEmpty();
            // 绝不发送 done=true，且底层响应已关闭
            assertThat(doneCount.get()).isEqualTo(0);
            assertThat(response.isClosed()).isTrue();
        }
    }

    /**
     * R2-P1-02 + R2-P1-01:
     * 1) @DownloadFile 返回 ForestResponse<InputStream>：文件流可读，同时原始 HTTP 响应已由框架关闭
     * 2) @DownloadFile 下载后文件反序列化目标 DTO 失败：isError()==true、getResult() 重抛转换异常、且完整文件保留
     */
    @Test
    public void testDownloadInputStreamClosesHttpResponseAndConversionFailurePreservesFile() throws Exception {
        for (String backend : new String[]{"httpclient", "okhttp3"}) {
            ForestConfiguration conf = ForestConfiguration.createConfiguration();
            conf.setBackendName(backend);
            conf.setJsonConverter(new com.dtflys.forest.converter.json.ForestJacksonConverter());
            DownloadRegressionClient client = conf.createInstance(DownloadRegressionClient.class);
            File dir = temporaryFolder.newFolder("dl-owner-" + backend);

            // 1) @DownloadFile 返回 ForestResponse<InputStream>
            server.enqueue(new MockResponse().setBody("downloaded-stream-body"));
            ForestResponse<InputStream> streamResp = client.downloadAsInputStreamResponse(
                    server.getPort(), dir.getAbsolutePath(), "as-stream.txt");
            assertThat(streamResp.isSuccess()).isTrue();
            assertThat(streamResp.isClosed()).as("HTTP response must be closed for @DownloadFile+InputStream backend=" + backend).isTrue();
            try (InputStream fileIn = streamResp.getResult()) {
                assertThat(IOUtils.toString(fileIn, StandardCharsets.UTF_8)).isEqualTo("downloaded-stream-body");
            }

            // 2) @DownloadFile + 下载后转换 DTO 失败
            String badJson = "{\"count\":\"not-an-int\"}";
            server.enqueue(new MockResponse().setBody(badJson));
            ForestResponse<StrictNumericDto> dtoResp = client.downloadAndConvertDto(
                    server.getPort(), dir.getAbsolutePath(), "bad-dto.json");
            assertThat(dtoResp.isError()).as("backend=" + backend).isTrue();
            assertThat(dtoResp.getException()).isInstanceOf(ForestHandlerException.class);
            assertThatThrownBy(dtoResp::getResult).isInstanceOf(ForestHandlerException.class);
            // 已完整校验落盘的目标文件应被保留
            File savedBadJson = new File(dir, "bad-dto.json");
            assertThat(savedBadJson).exists();
            assertThat(new String(Files.readAllBytes(savedBadJson.toPath()), StandardCharsets.UTF_8)).isEqualTo(badJson);
        }
    }

    /**
     * P0-03 + R2-P1-04: 单连接池（maxConnections=1）下连续发生 404/500、路径穿越拒绝、前置拦截器抛错，
     * 随后正常下载仍能立刻成功，证明错误路径未泄漏 HTTP 连接或请求池槽位
     */
    @Test(timeout = 20000)
    public void testDownloadErrorPathsDoNotLeakConnectionsInSingleConnectionPool() throws Exception {
        for (String backend : new String[]{"httpclient", "okhttp3"}) {
            ForestConfiguration conf = ForestConfiguration.createConfiguration();
            conf.setBackendName(backend);
            conf.setMaxConnections(1);
            conf.setMaxRouteConnections(1);
            conf.setMaxRequestQueueSize(1);
            conf.setConnectTimeout(3000);
            conf.setReadTimeout(3000);
            DownloadRegressionClient client = conf.createInstance(DownloadRegressionClient.class);
            File dir = temporaryFolder.newFolder("single-conn-" + backend);

            // 1) 404
            server.enqueue(new MockResponse().setResponseCode(404).setBody("not found body"));
            assertThatThrownBy(() -> client.downloadFileNoProgress(server.getPort(), dir.getAbsolutePath(), "f404.txt"))
                    .isInstanceOf(ForestRuntimeException.class);

            // 2) 500
            server.enqueue(new MockResponse().setResponseCode(500).setBody("server error body"));
            assertThatThrownBy(() -> client.downloadFileNoProgress(server.getPort(), dir.getAbsolutePath(), "f500.txt"))
                    .isInstanceOf(ForestRuntimeException.class);

            // 3) 恶意路径穿越 Content-Disposition 提前拒绝
            server.enqueue(new MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Disposition", "attachment; filename=\"../../escape.txt\"")
                    .setBody("evil-payload-should-abort-without-leaking"));
            assertThatThrownBy(() -> client.downloadWithRemoteName(server.getPort(), dir.getAbsolutePath()))
                    .isInstanceOf(ForestRuntimeException.class);

            // 4) 前置成功拦截器在 DownloadLifeCycle.onSuccess 前抛错
            server.enqueue(new MockResponse().setResponseCode(200).setBody("never-downloaded-body"));
            assertThatThrownBy(() -> conf.get("http://localhost:" + server.getPort() + "/pre-fail")
                    .addInterceptor(new Interceptor<Object>() {
                        @Override
                        public void onSuccess(Object data, ForestRequest request, ForestResponse response) {
                            throw new IllegalStateException("pre-download-interceptor-failed");
                        }
                    })
                    .setDownloadFile(dir.getAbsolutePath(), "never.txt")
                    .execute(File.class))
                    .isInstanceOf(IllegalStateException.class);

            // 5) 随后正常下载必须成功（若前面任一路径泄漏了单连接池连接，此处会超时卡死）
            server.enqueue(new MockResponse().setResponseCode(200).setBody("healthy-after-errors"));
            File okFile = client.downloadFileNoProgress(server.getPort(), dir.getAbsolutePath(), "healthy.txt");
            assertThat(new String(Files.readAllBytes(okFile.toPath()), StandardCharsets.UTF_8))
                    .isEqualTo("healthy-after-errors");
            assertThat(conf.getPool().getRunningPoolSize()).isEqualTo(0);
        }
    }
}
