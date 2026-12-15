package com.dtflys.forest.backend.okhttp3.response;

import com.dtflys.forest.handler.LifeCycleHandler;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.utils.ForestProgress;
import okhttp3.MediaType;
import okhttp3.ResponseBody;
import okio.*;

import java.io.IOException;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

public class OkHttpResponseBody extends ResponseBody {

    private final ForestRequest request;
    private final ResponseBody responseBody;
    private final LifeCycleHandler handler;
    private BufferedSource bufferedSource;
    private long contentLength = -1;
    private final long progressStep;
    private long currentStep = 0;

    public OkHttpResponseBody(ForestRequest request, ResponseBody responseBody, LifeCycleHandler handler) {
        this.request = request;
        this.responseBody = responseBody;
        this.handler = handler;
        this.progressStep = request.getProgressStep();
    }


    @Override
    public MediaType contentType() {
        return responseBody.contentType();
    }

    @Override
    public long contentLength() {
        if (contentLength < 0) {
            contentLength = responseBody.contentLength();
        }
        return contentLength;
    }


    @Override
    public BufferedSource source() {
        // 非下载上传请求已由请求体上报上传进度，响应侧直接透传原始流，防止空 200 响应追加 0/0 覆盖上传完成态
        if (request != null && request.isUploadProgressEnabled() && !request.isDownloadFile()) {
            return responseBody.source();
        }
        if (bufferedSource == null) {
            bufferedSource = Okio.buffer(source(responseBody.source()));
        }
        return bufferedSource;
    }

    @Override
    public void close() {
        super.close();
    }

    private Source source(Source source) {

        return new ForwardingSource(source) {
            long readBytes = 0L;
            final AtomicReference<ForestProgress> progressReference = new AtomicReference<>(null);
            final Boolean[] isBegin = {null};

            @Override
            public long read(Buffer sink, long byteCount) throws IOException {
                if (isBegin[0] == null) {
                    isBegin[0] = true;
                } else {
                    isBegin[0] = false;
                }

                final long totalLength = contentLength();
                final long bytesRead = super.read(sink, byteCount);
                final ForestProgress progress = Optional.ofNullable(progressReference.get())
                        .orElseGet(() -> {
                            final ForestProgress prg = new ForestProgress(request, totalLength);
                            progressReference.set(prg);
                            return prg;
                        });
                if (progress.isDone()) {
                    return bytesRead;
                }
                progress.setBegin(isBegin[0]);
                if (totalLength >= 0) {
                    if (bytesRead == -1) {
                        // 仅空文件（totalLength == 0）在首次 EOF 触发完成；已知正长度提前 EOF 绝不误报完成
                        if (totalLength == 0L && !progress.isDone()) {
                            progress.setCurrentBytes(0L);
                            progress.setDone(true);
                            handler.handleProgress(request, progress);
                        }
                        return bytesRead;
                    }
                    readBytes += bytesRead;
                    progress.setCurrentBytes(readBytes);
                    currentStep += bytesRead;
                    if (readBytes >= totalLength) {
                        // progress is done
                        progress.setDone(true);
                        handler.handleProgress(request, progress);
                    } else if (progressStep <= 0) {
                        // 非正步长防御：与 HttpClient 保持一致，避免 while 死循环
                        currentStep = 0L;
                        progress.setDone(false);
                        handler.handleProgress(request, progress);
                    } else {
                        while (currentStep >= progressStep) {
                            currentStep = currentStep - progressStep;
                            progress.setDone(false);
                            // invoke progress listener
                            handler.handleProgress(request, progress);
                            progress.setBegin(false);
                        }
                    }
                }
                return bytesRead;
            }
        };
    }
}
