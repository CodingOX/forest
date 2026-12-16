package com.dtflys.forest.backend.okhttp3.body;

import com.dtflys.forest.http.ForestRequest;
import okhttp3.MediaType;
import okhttp3.RequestBody;
import okio.BufferedSink;

import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * OkHttp 流式请求体：以固定 8KB 缓冲区从 InputStream 分块写入 BufferedSink，
 * 避免上传大文件或流式 @DataFile 时一次性将完整内容加载进内存引发 OOM。
 */
public class OkHttpStreamingBody extends RequestBody {

    private static final int BUFFER_SIZE = 8192;

    private final MediaType contentType;
    private final InputStream inputStream;
    private final long contentLength;
    private final ForestRequest request;
    private final boolean repeatable;
    private final AtomicBoolean consumed = new AtomicBoolean(false);

    public OkHttpStreamingBody(MediaType contentType, InputStream inputStream, long contentLength) {
        this(contentType, inputStream, contentLength, null, false);
    }

    public OkHttpStreamingBody(MediaType contentType,
                               InputStream inputStream,
                               long contentLength,
                               ForestRequest request,
                               boolean repeatable) {
        this.contentType = contentType;
        this.inputStream = inputStream;
        this.contentLength = contentLength;
        this.request = request;
        this.repeatable = repeatable;
    }

    @Override
    public MediaType contentType() {
        return contentType;
    }

    @Override
    public long contentLength() throws IOException {
        return contentLength;
    }

    @Override
    public boolean isOneShot() {
        // InputStream 默认一次性消费，标记 one-shot 避免 OkHttp 内部自动重试二次读取已关闭的流
        return true;
    }

    @Override
    public void writeTo(BufferedSink sink) throws IOException {
        if (!consumed.compareAndSet(false, true)) {
            throw new IOException("One-shot streaming request body has already been consumed");
        }
        if (request != null && !repeatable) {
            // 一旦不可重放流开始写入线缆，即锁定 Forest 重试护栏禁止二次发送
            request.setOneShotBodyConsumed(true);
        }
        if (inputStream == null) {
            return;
        }
        final byte[] buffer = new byte[BUFFER_SIZE];
        try {
            int bytesRead;
            while ((bytesRead = inputStream.read(buffer)) != -1) {
                sink.write(buffer, 0, bytesRead);
            }
            sink.flush();
        } finally {
            inputStream.close();
        }
    }
}
