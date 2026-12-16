package com.dtflys.forest.backend.httpclient.body;

import com.dtflys.forest.handler.LifeCycleHandler;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.utils.ForestProgress;
import org.apache.http.entity.ByteArrayEntity;
import org.apache.http.util.Args;

import java.io.IOException;
import java.io.OutputStream;

/**
 * HttpClient 二进制直传分块进度实体：
 * 以 8KB 分块写出并在实际写入与 {@code flush()} 成功后上报上传进度，支持 0 字节体与重试安全。
 */
public class HttpclientProgressByteArrayEntity extends ByteArrayEntity {

    private static final int CHUNK_SIZE = 8192;

    private final ForestRequest request;
    private final byte[] data;
    private final LifeCycleHandler handler;
    private final long progressStep;

    public HttpclientProgressByteArrayEntity(final ForestRequest request,
                                             final byte[] bytes,
                                             final LifeCycleHandler handler) {
        super(bytes != null ? bytes : new byte[0]);
        this.request = request;
        this.data = bytes != null ? bytes : new byte[0];
        this.handler = handler;
        this.progressStep = request.getProgressStep();
    }

    @Override
    public void writeTo(final OutputStream outstream) throws IOException {
        Args.notNull(outstream, "Output stream");
        if (handler == null) {
            outstream.write(data);
            outstream.flush();
            return;
        }
        final long totalLength = data.length;
        final ForestProgress progress = new ForestProgress(request, totalLength);
        long writtenBytes = 0L;
        long currentStep = 0L;
        boolean begun = false;
        int offset = 0;
        while (offset < data.length) {
            final int chunk = Math.min(CHUNK_SIZE, data.length - offset);
            // 先完成底层输出流写入，再推进进度计数
            outstream.write(data, offset, chunk);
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
        // 仅在 flush() 成功后发送最终 done=true 完成回调
        outstream.flush();
        progress.setBegin(!begun);
        progress.setCurrentBytes(totalLength);
        progress.setDone(true);
        handler.handleProgress(request, progress);
    }
}
