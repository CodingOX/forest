package com.dtflys.forest.backend.okhttp3.body;

import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;
import okio.BufferedSink;

import java.io.IOException;

/**
 * 含一次性流 Part 的 MultipartBody 透传包装：
 * OkHttp 4 的 {@link MultipartBody} 为 final 且默认 {@code isOneShot() == false}，
 * 通过本轻量委派显式向上游透传 {@code isOneShot() == true}，阻止 OkHttp 内部自动重试消费已关闭流。
 */
public class OkHttpOneShotMultipartBody extends RequestBody {

    private final MultipartBody delegate;

    public OkHttpOneShotMultipartBody(final MultipartBody delegate) {
        this.delegate = delegate;
    }

    public MultipartBody getDelegate() {
        return delegate;
    }

    @Override
    public MediaType contentType() {
        return delegate.contentType();
    }

    @Override
    public long contentLength() throws IOException {
        return delegate.contentLength();
    }

    @Override
    public boolean isOneShot() {
        return true;
    }

    @Override
    public void writeTo(final BufferedSink sink) throws IOException {
        delegate.writeTo(sink);
    }
}
