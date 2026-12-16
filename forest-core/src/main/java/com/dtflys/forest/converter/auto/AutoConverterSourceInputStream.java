package com.dtflys.forest.converter.auto;

import java.io.IOException;
import java.io.InputStream;

public class AutoConverterSourceInputStream extends InputStream {

    final byte first;

    private final InputStream inputStream;

    boolean firstRead = false;

    public AutoConverterSourceInputStream(byte first, InputStream inputStream) {
        this.inputStream = inputStream;
        this.first = first;
    }

    @Override
    public int read() throws IOException {
        if (firstRead) {
            return inputStream.read();
        }
        firstRead = true;
        // 按无符号字节（0..255）返回首字节，避免负值（如 UTF-8 多字节首字节 0xE4）被误判为负数或 EOF
        return first & 0xFF;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        if (b == null) {
            throw new NullPointerException();
        }
        if (off < 0 || len < 0 || len > b.length - off) {
            throw new IndexOutOfBoundsException();
        }
        if (len == 0) {
            return 0;
        }
        if (firstRead) {
            return inputStream.read(b, off, len);
        }
        firstRead = true;
        b[off] = first;
        if (len == 1) {
            return 1;
        }
        int remaining = inputStream.read(b, off + 1, len - 1);
        return remaining == -1 ? 1 : 1 + remaining;
    }

    @Override
    public void close() throws IOException {
        inputStream.close();
    }
}
