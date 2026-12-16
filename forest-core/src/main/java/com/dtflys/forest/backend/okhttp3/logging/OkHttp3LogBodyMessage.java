package com.dtflys.forest.backend.okhttp3.logging;

import com.dtflys.forest.backend.ContentType;
import com.dtflys.forest.backend.okhttp3.body.OkHttpMultipartBody;
import com.dtflys.forest.backend.okhttp3.body.OkHttpOneShotMultipartBody;
import com.dtflys.forest.backend.okhttp3.body.OkHttpProgressBinaryBody;
import com.dtflys.forest.backend.okhttp3.body.OkHttpTextPartBody;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.logging.LogBodyMessage;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;
import okio.BufferedSink;
import okio.Okio;
import okio.Sink;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedList;
import java.util.List;

/**
 * OkHttp3后端的请求头日志消息
 *
 * @author gongjun[jun.gong@thebeastshop.com]
 * @since 2020-10-16 14:22
 */
public class OkHttp3LogBodyMessage implements LogBodyMessage {

    /**
     * 表单文本字段日志最大输出字符数（64 KiB），避免超大文本字段污染日志或撑爆内存
     */
    private static final int MAX_TEXT_PART_LOG_LENGTH = 64 * 1024;

    private final RequestBody requestBody;

    public OkHttp3LogBodyMessage(RequestBody requestBody) {
        this.requestBody = requestBody;
    }

    private static String formatTextPartForLog(final String rawText) {
        if (rawText == null) {
            return "";
        }
        final boolean truncated = rawText.length() > MAX_TEXT_PART_LOG_LENGTH;
        final String preview = truncated ? rawText.substring(0, MAX_TEXT_PART_LOG_LENGTH) : rawText;
        final String normalized = preview.replace("\r\n", "\\n").replace("\n", "\\n").replace("\r", "\\n");
        return truncated ? normalized + "...(truncated)" : normalized;
    }

    private String getLogContentForStringBody(RequestBody requestBody) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final Sink sink = Okio.sink(out);
        final BufferedSink bufferedSink = Okio.buffer(sink);
        try {
            requestBody.writeTo(bufferedSink);
        } catch (IOException ignored) {
            return null;
        } finally {
            try {
                bufferedSink.close();
            } catch (IOException ignored) {
            }
        }
        final MediaType mediaType = requestBody.contentType();
        final java.nio.charset.Charset charset = mediaType != null && mediaType.charset() != null
                ? mediaType.charset()
                : StandardCharsets.UTF_8;
        final InputStream inputStream = new ByteArrayInputStream(out.toByteArray());
        final BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, charset));
        final StringBuilder builder = new StringBuilder();
        String line;
        try {
            final List<String> lines = new LinkedList<>();
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
            for (int i = 0, len = lines.size(); i < len; i++) {
                builder.append(lines.get(i));
                if (i < len - 1) {
                    builder.append("\\n");
                }
            }
            return builder.toString();
        } catch (IOException ignored) {
        }
        return null;
    }


    @Override
    public String getBodyString() {
        if (requestBody == null) {
            return null;
        }
        final RequestBody effectiveBody = requestBody instanceof OkHttpOneShotMultipartBody
                ? ((OkHttpOneShotMultipartBody) requestBody).getDelegate()
                : requestBody;
        // 对上传进度包装体及非 Multipart 的一次性流请求体直接输出长度，严禁在日志阶段调用 writeTo 触发重放或误发进度
        if (effectiveBody instanceof OkHttpProgressBinaryBody
                || effectiveBody instanceof OkHttpMultipartBody
                || (!(effectiveBody instanceof MultipartBody) && effectiveBody.isOneShot())) {
            try {
                return "[Binary length=" + effectiveBody.contentLength() + "]";
            } catch (IOException e) {
                throw new ForestRuntimeException(e);
            }
        }
        final MediaType mediaType = effectiveBody.contentType();
        if (mediaType == null) {
            return getLogContentForStringBody(effectiveBody);
        }
        final ContentType contentType = new ContentType(mediaType.toString(), StandardCharsets.UTF_8);
        if (contentType.isMultipart() && effectiveBody instanceof MultipartBody) {
            final StringBuilder builder = new StringBuilder();
            try {
                final MultipartBody multipartBody = (MultipartBody) effectiveBody;
                final String boundary = multipartBody.boundary();
                Long contentLength = null;
                try {
                    contentLength = multipartBody.contentLength();
                } catch (IOException e) {
                }
                builder.append("[")
                        .append("boundary=")
                        .append(boundary);
                if (contentLength != null) {
                    builder.append("; length=").append(contentLength);
                }
                builder.append("] parts:");
                final List<MultipartBody.Part> parts = multipartBody.parts();
                for (final MultipartBody.Part part : parts) {
                    final RequestBody partBody = part.body();
                    final List<String> disposition = part.headers() != null
                            ? part.headers().values("Content-Disposition")
                            : null;
                    builder.append("\n             -- [")
                            .append(disposition != null && !disposition.isEmpty() ? disposition.get(0) : "");
                    // 严格白名单：仅直接读取框架创建的 OkHttpTextPartBody 内存文本，绝不对未知/文件/流式 part 调用 writeTo()
                    if (partBody instanceof OkHttpTextPartBody) {
                        builder.append("; content-type=\"")
                                .append(partBody.contentType())
                                .append("\"");
                        builder.append("; value=\"")
                                .append(formatTextPartForLog(((OkHttpTextPartBody) partBody).getText()))
                                .append("\"]");
                    } else {
                        Long length = null;
                        try {
                            length = partBody.contentLength();
                        } catch (IOException e) {
                        }
                        if (length != null) {
                            builder.append("; length=").append(length);
                        }
                        builder.append("; content-type=\"")
                                .append(partBody.contentType())
                                .append("\"");
                        builder.append("]");
                    }
                }
            } catch (Throwable th) {
            }
            return builder.toString();
        } else if (contentType.isBinary()) {
            try {
                return "[Binary length=" + effectiveBody.contentLength() + "]";
            } catch (IOException e) {
                throw new ForestRuntimeException(e);
            }
        }
        return getLogContentForStringBody(effectiveBody);
    }
}
