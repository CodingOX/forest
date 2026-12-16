package com.dtflys.forest.converter.text;

import cn.hutool.core.util.StrUtil;
import com.dtflys.forest.converter.ConvertOptions;
import com.dtflys.forest.converter.ForestConverter;
import com.dtflys.forest.converter.ForestEncoder;
import com.dtflys.forest.exceptions.ForestConvertException;
import com.dtflys.forest.http.ForestBody;
import com.dtflys.forest.http.ForestRequestBody;
import com.dtflys.forest.http.body.BinaryRequestBody;
import com.dtflys.forest.http.body.NameValueRequestBody;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.utils.ForestDataType;
import com.dtflys.forest.utils.StringUtils;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Type;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

public class DefaultTextConverter implements ForestConverter<String>, ForestEncoder {

    @Override
    public <T> T convertToJavaObject(String source, Type targetType) {
        return (T) source;
    }

    @Override
    public <T> T convertToJavaObject(byte[] source, Class<T> targetType, Charset charset) {
        final String str = StringUtils.fromBytes(source, charset);
        try {
            return (T) str;
        } catch (Throwable th) {
            throw new ForestConvertException(this, th);
        }
    }

    @Override
    public <T> T convertToJavaObject(byte[] source, Type targetType, Charset charset) {
        final String str = StringUtils.fromBytes(source, charset);
        try {
            return (T) str;
        } catch (Throwable th) {
            throw new ForestConvertException(this, th);
        }
    }

    @Override
    public ForestDataType getDataType() {
        return ForestDataType.TEXT;
    }

    @Override
    public String encodeToString(Object obj) {
        return null;
    }

    private static final int MAX_BYTE_ARRAY_SIZE = Integer.MAX_VALUE - 8;

    private static boolean isBinaryBody(final ForestRequestBody item) {
        return item instanceof BinaryRequestBody
                || (item != null && item.getDefaultBodyType() == ForestDataType.BINARY);
    }

    @Override
    public byte[] encodeRequestBody(ForestBody body, Charset charset, ConvertOptions options) {
        if (charset == null) {
            charset = StandardCharsets.UTF_8;
        }
        if (body == null || body.isEmpty()) {
            return new byte[0];
        }
        if (body.size() == 1) {
            final ForestRequestBody single = body.get(0);
            // 二进制请求体直接透传原始字节，避免经 toString() 解码再重编码破坏 gzip 等非文本字节流
            if (isBinaryBody(single)) {
                final byte[] bytes = single.getByteArray();
                return bytes != null ? bytes : new byte[0];
            }
            final String strBody = single == null ? null : single.toString();
            return strBody == null ? new byte[0] : strBody.getBytes(charset);
        }
        boolean hasBinary = false;
        for (ForestRequestBody bodyItem : body) {
            if (isBinaryBody(bodyItem)) {
                hasBinary = true;
                break;
            }
        }
        // 纯非二进制多段保持一次性 StringBuilder 编码，避免 UTF-16 等字符集产生重复 BOM
        if (!hasBinary) {
            final StringBuilder builder = new StringBuilder();
            ForestRequestBody lastBodyItem = null;
            for (ForestRequestBody bodyItem : body) {
                if (lastBodyItem != null && lastBodyItem instanceof NameValueRequestBody) {
                    builder.append("&");
                }
                if (bodyItem != null) {
                    builder.append(bodyItem.toString());
                }
                lastBodyItem = bodyItem;
            }
            final String strBody = builder.toString();
            return strBody.getBytes(charset);
        }
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final byte[] ampBytes = "&".getBytes(charset);
        long total = 0L;
        ForestRequestBody lastBodyItem = null;
        for (ForestRequestBody bodyItem : body) {
            if (lastBodyItem != null && lastBodyItem instanceof NameValueRequestBody) {
                total = appendBytesChecked(out, ampBytes, total);
            }
            if (bodyItem != null) {
                final byte[] chunk;
                if (isBinaryBody(bodyItem)) {
                    chunk = bodyItem.getByteArray();
                } else {
                    final String str = bodyItem.toString();
                    chunk = str == null ? null : str.getBytes(charset);
                }
                if (chunk != null && chunk.length > 0) {
                    total = appendBytesChecked(out, chunk, total);
                }
            }
            lastBodyItem = bodyItem;
        }
        return out.toByteArray();
    }

    private static long appendBytesChecked(ByteArrayOutputStream out, byte[] chunk, long currentTotal) {
        final long nextTotal = currentTotal + chunk.length;
        if (nextTotal > MAX_BYTE_ARRAY_SIZE) {
            throw new ForestRuntimeException(
                    "[Forest] Encoded request body exceeds maximum byte[] capacity (" + MAX_BYTE_ARRAY_SIZE + " bytes)");
        }
        out.write(chunk, 0, chunk.length);
        return nextTotal;
    }
}
