package com.dtflys.forest.http.body;

import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.utils.ForestDataType;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicBoolean;

public class InputStreamRequestBody extends BinaryRequestBody {

    /**
     * 防止多段或超大流在单次 byte[] 实体化时触发数组长度整数溢出
     */
    private static final int MAX_BYTE_ARRAY_SIZE = Integer.MAX_VALUE - 8;

    private static final int READ_BUFFER_SIZE = 8192;

    /**
     * 将输入流与其一次性消费标记绑定为不可变持有器：
     * clone() 共享同一 holder 以防重复读取/重试静默发空体；
     * setInputStream() 原子替换为全新 holder 以隔离历史 clone 副本。
     */
    private static final class StreamHolder {
        final InputStream stream;
        final AtomicBoolean consumed = new AtomicBoolean(false);

        StreamHolder(InputStream stream) {
            this.stream = stream;
        }
    }

    private volatile StreamHolder holder;

    public InputStreamRequestBody(InputStream inputStream) {
        this.holder = new StreamHolder(inputStream);
    }

    private InputStreamRequestBody(StreamHolder holder) {
        this.holder = holder;
    }

    @Override
    public InputStream getInputStream() {
        return holder.stream;
    }

    public void setInputStream(InputStream inputStream) {
        // 换流时创建全新 StreamHolder，绝不复位旧流标记，避免污染历史 clone 副本
        this.holder = new StreamHolder(inputStream);
    }

    @Override
    public byte[] getByteArray() {
        // 入口捕获局部快照，确保并发换流时 consumed 标记与被读/被关的 stream 严格成对
        final StreamHolder current = this.holder;
        final InputStream in = current.stream;
        if (in == null) {
            return new byte[0];
        }
        if (!current.consumed.compareAndSet(false, true)) {
            throw new ForestRuntimeException(
                    "[Forest] InputStreamRequestBody is one-shot and has already been consumed; " +
                    "cannot be re-encoded or retried. Use byte[] or File body for repeatable requests.");
        }
        Throwable primaryError = null;
        try {
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            final byte[] buffer = new byte[READ_BUFFER_SIZE];
            long total = 0L;
            int n;
            while ((n = in.read(buffer)) != -1) {
                total += n;
                if (total > MAX_BYTE_ARRAY_SIZE) {
                    throw new ForestRuntimeException(
                            "[Forest] InputStreamRequestBody exceeds maximum byte[] capacity (" + MAX_BYTE_ARRAY_SIZE + " bytes)");
                }
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        } catch (IOException e) {
            primaryError = e;
            throw new ForestRuntimeException(e);
        } catch (Throwable th) {
            primaryError = th;
            throw th;
        } finally {
            try {
                in.close();
            } catch (IOException closeEx) {
                if (primaryError != null) {
                    primaryError.addSuppressed(closeEx);
                } else {
                    throw new ForestRuntimeException(closeEx);
                }
            }
        }
    }

    @Override
    public ForestDataType getDefaultBodyType() {
        return ForestDataType.BINARY;
    }

    @Override
    public InputStreamRequestBody clone() {
        // 克隆体共享底层流的消费状态，防止重试或重定向静默发送 0 字节
        final InputStreamRequestBody newBody = new InputStreamRequestBody(this.holder);
        newBody.setDefaultValue(getDefaultValue());
        return newBody;
    }
}
