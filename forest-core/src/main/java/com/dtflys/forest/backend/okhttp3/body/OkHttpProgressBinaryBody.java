package com.dtflys.forest.backend.okhttp3.body;

import com.dtflys.forest.handler.LifeCycleHandler;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.utils.ForestProgress;
import okhttp3.MediaType;
import okhttp3.RequestBody;
import okio.Buffer;
import okio.BufferedSink;

import java.io.IOException;

/**
 * OkHttp3 二进制直传分块进度请求体：
 * 以 8KB 分块写入并在底层写入与 {@code flush()} 成功后上报上传进度，支持 0 字节体与可重放重试。
 */
public class OkHttpProgressBinaryBody extends RequestBody {

    private static final int CHUNK_SIZE = 8192;

    private final ForestRequest request;
    private final byte[] bytes;
    private final MediaType contentType;
    private final LifeCycleHandler handler;
    private final long progressStep;

    public OkHttpProgressBinaryBody(final ForestRequest request,
                                    final byte[] bytes,
                                    final MediaType contentType,
                                    final LifeCycleHandler handler) {
        this.request = request;
        this.bytes = bytes != null ? bytes : new byte[0];
        this.contentType = contentType;
        this.handler = handler;
        this.progressStep = request.getProgressStep();
    }

    @Override
    public MediaType contentType() {
        return contentType;
    }

    @Override
    public long contentLength() {
        return bytes.length;
    }

    @Override
    public void writeTo(final BufferedSink sink) throws IOException {
        // 防御性隔离：若外层仅将内容写入内存 Buffer（如日志快照），跳过进度回调
        if (handler == null || sink instanceof Buffer) {
            sink.write(bytes);
            sink.flush();
            return;
        }
        final long totalLength = bytes.length;
        final ForestProgress progress = new ForestProgress(request, totalLength);
        long writtenBytes = 0L;
        long currentStep = 0L;
        boolean begun = false;
        int offset = 0;
        while (offset < bytes.length) {
            final int chunk = Math.min(CHUNK_SIZE, bytes.length - offset);
            // 先完成实际写入，再累计进度，防止写失败时误报进度
            sink.write(bytes, offset, chunk);
            offset += chunk;
            writtenBytes += chunk;
            currentStep += chunk;
            if (writtenBytes < totalLength) {
                if (progressStep <= 0) {
                    currentStep = 0L;
                    progress.setBegin(!begun);
                    begun = true;
                    progress.setCurrentBytes(writtenBytes);
                    progress.setDone(false);
                    handler.handleProgress(request, progress);
                } else {
                    while (currentStep >= progressStep) {
                        currentStep -= progressStep;
                        progress.setBegin(!begun);
                        begun = true;
                        progress.setCurrentBytes(writtenBytes);
                        progress.setDone(false);
                        handler.handleProgress(request, progress);
                    }
                }
            }
        }
        // flush 成功后再发送最终 done=true 回调，避免末次写入/刷新失败时误报上传完成
        sink.flush();
        progress.setBegin(!begun);
        progress.setCurrentBytes(totalLength);
        progress.setDone(true);
        handler.handleProgress(request, progress);
    }
}
