package com.dtflys.forest.backend.httpclient.response;

import com.dtflys.forest.backend.ContentType;
import com.dtflys.forest.handler.LifeCycleHandler;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.utils.ForestProgress;
import org.apache.http.Header;
import org.apache.http.HttpEntity;

import java.io.*;

public class HttpclientEntity implements HttpEntity {

    private final ForestRequest request;

    private final HttpEntity entity;

    private final LifeCycleHandler handler;

    private final long progressStep;

    ContentType contentType;

    public HttpclientEntity(ForestRequest request, HttpEntity entity, LifeCycleHandler handler) {
        this.request = request;
        this.entity = entity;
        this.handler = handler;
        this.progressStep = request.getProgressStep();
    }

    @Override
    public boolean isRepeatable() {
        return entity.isRepeatable();
    }

    @Override
    public boolean isChunked() {
        return entity.isChunked();
    }

    @Override
    public long getContentLength() {
        return entity.getContentLength();
    }

    @Override
    public Header getContentType() {
        return entity.getContentType();
    }

    @Override
    public Header getContentEncoding() {
        return entity.getContentEncoding();
    }

    @Override
    public InputStream getContent() throws IOException, UnsupportedOperationException {
        // 非下载上传请求已由请求体上报上传进度，响应侧直接透传原始流，防止空 200 响应追加 0/0 覆盖上传完成态
        if (request != null && request.isUploadProgressEnabled() && !request.isDownloadFile()) {
            return entity.getContent();
        }
        final long totalLength = getContentLength();
        // Apache HttpClient 对 Content-Length: 0 的 EmptyInputStream 返回 isStreaming() == false，需一并纳入零字节完成进度通知
        if (isStreaming() || totalLength == 0L) {
            final InputStream in = entity.getContent();
            if (request.isReceiveStream() && !request.isDownloadFile()) {
                return in;
            }
            if (totalLength < 0 || handler == null) {
                // 未知长度（如 chunked）或无进度处理器时直接透传原始流，不缓冲也不伪造百分比
                return in;
            }
            // 使用流式进度包装器边读边上报，彻底消除旧版 ByteArrayOutputStream 全量缓冲导致的大文件下载 OOM
            return new ProgressInputStream(in, request, handler, totalLength, progressStep);
        }
        return entity.getContent();
    }

    /**
     * 流式下载进度包装输入流：进度状态完全局部化，仅在真实读取网络字节时按步长回调，严禁提前全量读入内存
     */
    private static final class ProgressInputStream extends FilterInputStream {

        private final ForestRequest request;
        private final LifeCycleHandler handler;
        private final long totalLength;
        private final long progressStep;
        private final ForestProgress progress;
        private long readBytes = 0L;
        private long currentStep = 0L;
        private boolean begun = false;
        private boolean done = false;

        ProgressInputStream(InputStream in, ForestRequest request, LifeCycleHandler handler, long totalLength, long progressStep) {
            super(in);
            this.request = request;
            this.handler = handler;
            this.totalLength = totalLength;
            this.progressStep = progressStep;
            this.progress = new ForestProgress(request, totalLength);
        }

        @Override
        public int read() throws IOException {
            final int b = in.read();
            if (b == -1) {
                onEof();
            } else {
                onBytesRead(1);
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            final int n = in.read(b, off, len);
            if (n == -1) {
                onEof();
            } else if (n > 0) {
                onBytesRead(n);
            }
            return n;
        }

        private void onBytesRead(final int n) {
            readBytes += n;
            currentStep += n;
            progress.setCurrentBytes(readBytes);
            if (done) {
                return;
            }
            progress.setBegin(!begun);
            begun = true;
            if (readBytes >= totalLength) {
                done = true;
                progress.setDone(true);
                handler.handleProgress(request, progress);
            } else if (progressStep <= 0) {
                // 非正步长防御：避免 while 死循环，改为每次有效读取最多上报一次
                currentStep = 0L;
                progress.setDone(false);
                handler.handleProgress(request, progress);
            } else {
                while (currentStep >= progressStep) {
                    currentStep -= progressStep;
                    progress.setDone(false);
                    handler.handleProgress(request, progress);
                    progress.setBegin(false);
                }
            }
        }

        private void onEof() {
            // 仅空文件（totalLength == 0）在首次 EOF 时上报完成；已知正长度提前 EOF 绝不误报完成
            if (!done && totalLength == 0L) {
                progress.setBegin(!begun);
                begun = true;
                progress.setCurrentBytes(0L);
                progress.setDone(true);
                done = true;
                handler.handleProgress(request, progress);
            }
        }
    }

    @Override
    public void writeTo(OutputStream outputStream) throws IOException {
        entity.writeTo(outputStream);
    }


    @Override
    public boolean isStreaming() {
        return entity.isStreaming();
    }

    @Override
    public void consumeContent() throws IOException {
        entity.consumeContent();
    }
}
