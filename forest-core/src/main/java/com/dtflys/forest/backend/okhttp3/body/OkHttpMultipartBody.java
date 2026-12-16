package com.dtflys.forest.backend.okhttp3.body;

import com.dtflys.forest.handler.LifeCycleHandler;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.utils.ForestProgress;
import okhttp3.MediaType;
import okhttp3.RequestBody;
import okio.Buffer;
import okio.BufferedSink;
import okio.ForwardingSink;
import okio.Okio;

import java.io.IOException;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

public class OkHttpMultipartBody extends RequestBody {

    private final ForestRequest request;

    private final RequestBody requestBody;

    private final LifeCycleHandler handler;

    private long contentLength = -1;

    private final long progressStep;

    public OkHttpMultipartBody(ForestRequest request, RequestBody requestBody, LifeCycleHandler handler) {
        this.request = request;
        this.requestBody = requestBody;
        this.handler = handler;
        this.progressStep = request.getProgressStep();
    }

    @Override
    public MediaType contentType() {
        return requestBody.contentType();
    }

    @Override
    public boolean isOneShot() {
        // 透传内层请求体的一次性语义（如 OkHttpStreamingBody），避免重试链路误判可重放
        return requestBody.isOneShot();
    }

    @Override
    public long contentLength() {
        if (contentLength < 0) {
            try {
                contentLength = requestBody.contentLength();
            } catch (IOException ex) {
                contentLength = -1;
            }
        }
        return contentLength;
    }

    @Override
    public void writeTo(BufferedSink sink) throws IOException {
        if (handler == null || sink instanceof Buffer) {
            requestBody.writeTo(sink);
            sink.flush();
            return;
        }
        final long totalLength = contentLength();
        final ForestProgress progress = new ForestProgress(request, totalLength);
        // 每次 writeTo 均使用局部状态，防止重试或重复写入残留旧计数
        final long[] writtenBytes = {0L};
        final long[] currentStep = {0L};
        final boolean[] begun = {false};
        final ForwardingSink forwardingSink = new ForwardingSink(sink) {
            @Override
            public void write(Buffer source, long byteCount) throws IOException {
                // 先执行底层写入，确认未抛异常后再累加进度
                super.write(source, byteCount);
                if (byteCount <= 0) {
                    return;
                }
                writtenBytes[0] += byteCount;
                currentStep[0] += byteCount;
                // 已知长度时末段交由 flush() 成功后发送 done=true；未知长度（<0）按步长持续发送中间进度
                if (totalLength < 0 || writtenBytes[0] < totalLength) {
                    if (progressStep <= 0) {
                        currentStep[0] = 0L;
                        progress.setBegin(!begun[0]);
                        begun[0] = true;
                        progress.setCurrentBytes(writtenBytes[0]);
                        progress.setDone(false);
                        handler.handleProgress(request, progress);
                    } else {
                        while (currentStep[0] >= progressStep) {
                            currentStep[0] -= progressStep;
                            progress.setBegin(!begun[0]);
                            begun[0] = true;
                            progress.setCurrentBytes(writtenBytes[0]);
                            progress.setDone(false);
                            handler.handleProgress(request, progress);
                        }
                    }
                }
            }
        };
        final BufferedSink bufferedSink = Okio.buffer(forwardingSink);
        requestBody.writeTo(bufferedSink);
        bufferedSink.flush();
        // 仅在全部数据写完并 flush 成功后触发唯一一次 done=true 完成回调（涵盖 0 字节体与未知长度流）
        if ((totalLength >= 0 && writtenBytes[0] == totalLength) || totalLength < 0) {
            progress.setBegin(!begun[0]);
            progress.setCurrentBytes(writtenBytes[0]);
            progress.setDone(true);
            handler.handleProgress(request, progress);
        }
    }
}
