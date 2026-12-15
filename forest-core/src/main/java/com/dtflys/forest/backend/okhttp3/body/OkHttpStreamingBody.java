package com.dtflys.forest.backend.okhttp3.body;

import okhttp3.MediaType;
import okhttp3.RequestBody;
import okio.BufferedSink;

import java.io.IOException;
import java.io.InputStream;

/**
 * OkHttp 流式请求体：以固定 8KB 缓冲区从 InputStream 分块写入 BufferedSink，
 * 避免上传大文件或流式 @DataFile 时一次性将完整内容加载进内存引发 OOM。
 */
public class OkHttpStreamingBody extends RequestBody {

    private static final int BUFFER_SIZE = 8192;

    private final MediaType contentType;
    private final InputStream inputStream;
    private final long contentLength;

    public OkHttpStreamingBody(MediaType contentType, InputStream inputStream, long contentLength) {
        this.contentType = contentType;
        this.inputStream = inputStream;
        this.contentLength = contentLength;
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
