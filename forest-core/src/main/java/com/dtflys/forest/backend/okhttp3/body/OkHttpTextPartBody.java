package com.dtflys.forest.backend.okhttp3.body;

import okhttp3.MediaType;
import okhttp3.RequestBody;
import okio.BufferedSink;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * OkHttp3 表单文本 Part 请求体：直接持有内存文本与编码后的字节数组，
 * 供 {@code OkHttp3LogBodyMessage} 白名单安全直读，无需通过 {@code writeTo()} 重放请求体。
 */
public class OkHttpTextPartBody extends RequestBody {

    private final String text;
    private final byte[] bytes;
    private final MediaType contentType;

    public OkHttpTextPartBody(final String text, final MediaType mediaType) {
        this.text = text != null ? text : "";
        Charset charset = StandardCharsets.UTF_8;
        MediaType effectiveType = mediaType;
        if (mediaType != null) {
            final Charset declared = mediaType.charset();
            if (declared == null) {
                // 对齐 OkHttp RequestBody.create(String, MediaType) 行为，默认补充 UTF-8 字符集
                final MediaType withUtf8 = MediaType.parse(mediaType + "; charset=utf-8");
                if (withUtf8 != null) {
                    effectiveType = withUtf8;
                }
            } else {
                charset = declared;
            }
        }
        this.contentType = effectiveType;
        this.bytes = this.text.getBytes(charset);
    }

    public String getText() {
        return text;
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
        sink.write(bytes);
    }
}
