package com.dtflys.forest.backend.okhttp3.response;

import com.dtflys.forest.backend.ContentType;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestRequestType;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.reflection.MethodLifeCycleHandler;
import com.dtflys.forest.utils.GzipUtils;
import com.dtflys.forest.utils.ReflectUtils;
import com.dtflys.forest.utils.StringUtils;
import okhttp3.Headers;
import okhttp3.MediaType;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.apache.commons.io.IOUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * @author gongjun[jun.gong@thebeastshop.com]
 * @since 2018-02-27 15:05
 */
public class OkHttp3ForestResponse extends ForestResponse {

    private final Response okResponse;

    private final ResponseBody body;
    
    
    /**
     * 内容字节数组
     */
    private volatile byte[] bytes;

    public OkHttp3ForestResponse(ForestRequest request, Response okResponse, Date requestTime, Date responseTime) {
        this(request, okResponse, requestTime, responseTime, true);
    }

    protected OkHttp3ForestResponse(ForestRequest request, Response okResponse, Date requestTime, Date responseTime, boolean autoClosable) {
        super(request, requestTime, responseTime, autoClosable);
        this.okResponse = okResponse;
        if (okResponse == null) {
            this.body = null;
            this.statusCode = null;
            return;
        }
        final ForestRequestType type = request.type();
        if (ForestRequestType.HEAD != type) {
            this.body = okResponse.body();
        } else {
            this.body = null;
        }
        
        this.statusCode = okResponse.code();
        this.reasonPhrase = okResponse.message();
        setupHeaders();
        setupContentEncoding();
        setupContentTypeAndCharset();
        // 先记录原始响应体长度，再执行 setupGzip()（若需 GZIP 解压将置为 -1 避免 DownloadLifeCycle 误判截断）
        if (body != null) {
            this.contentLength = body.contentLength();
        }
        // 判断是否将Response数据按GZIP来解压
        setupGzip();
        if (autoClosable && !request.isReceiveStream()) {
            readContentAsString();
        }
    }

    /**
     * @author designer[19901753334@163.com]
     * @author gongjun[dt_flys@hotmail.com]
     * @date 2021/12/8 23:51
     **/
    private void setupContent() {
        if (request.isReceiveStream()
                || (contentType != null && contentType.canReadAsBinaryStream())) {
            final StringBuilder builder = new StringBuilder();
            builder.append("[stream content-type: ")
                    .append(contentType == null ? "undefined" : contentType.toString());
            if (contentEncoding != null) {
                builder.append("; content-encoding: ")
                        .append(contentEncoding);
            }
            if (charset != null) {
                builder.append("; charset: ")
                        .append(charset);
            }
            builder.append("; length: ")
                    .append(contentLength)
                    .append("]");
            this.content = builder.toString();
        } else {
            this.content = readContentAsString();
        }
    }

    @Override
    public String getContent() {
        if (content == null) {
            setupContent();
        }
        return content;
    }

    /**
     * @author designer[19901753334@163.com]
     * @date 2021/12/8 23:51
     **/
    private void setupGzip() {
        this.isGzip = request != null
                && request.isDecompressResponseGzipEnabled()
                && GzipUtils.matchesGzipEncoding(this.contentEncoding, request.getDecompressResponseGzipEncoding());
        if (this.isGzip) {
            // 解压前压缩传输长度不等于明文长度，置 -1 防止 DownloadLifeCycle 误抛 EOFException
            this.contentLength = -1L;
        }
    }

    private String readContentAsString() {
        try {
            bytes = getByteArray();
            if (bytes == null) {
                return null;
            }
            return byteToString(bytes);
        } catch (Exception e) {
            throw new ForestRuntimeException(e);
        }
    }

    private void setupHeaders() {
        if (okResponse != null) {
            Headers hs = okResponse.headers();
            Map<String, List<String>> hsMap = hs.toMultimap();
            for (Map.Entry<String, List<String>> entry : hsMap.entrySet()) {
                String name = entry.getKey();
                List<String> values = entry.getValue();
                for (String value : values) {
                    headers.addHeader(name, value);
                }
            }
        }
    }


    /**
     * 从响应体读取并设置 Content-Type 和 Charset
     * 
     * @author designer[19901753334@163.com]
     **/
    protected void setupContentTypeAndCharset() {
        if (body != null) {
            MediaType mediaType = body.contentType();
            if (mediaType != null) {
                // 使用完整的 mediaType 字符串构造 ContentType，保留 boundary 等响应参数（与 HttpClient 后端对齐）
                this.contentType = new ContentType(mediaType.toString(), StandardCharsets.UTF_8);
                Charset charset = mediaType.charset();
                if (charset != null) {
                    this.charset = charset.name();
                    return;
                }
            }
            setupResponseCharset();
        }
    }


    /**
     * @author designer[19901753334@163.com]
     * @date 2021/12/8 23:51
     **/
    private void setupResponseCharset() {
        if (StringUtils.isNotBlank(request.getResponseEncode())) {
            this.charset = request.getResponseEncode();
        } else if (contentType != null) {
            this.charset = this.contentType.getCharsetName();
        } else {
            if (this.contentEncoding != null) {
                try {
                    Charset.forName(this.contentEncoding);
                    this.charset = this.contentEncoding;
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * @author designer[19901753334@163.com]
     * @date 2021/12/8 23:51
     **/
    private void setupContentEncoding() {
        if (StringUtils.isEmpty(this.contentEncoding)) {
            this.contentEncoding = okResponse.header("Content-Encoding");
        }
    }

    @Override
    public InputStream getInputStream() throws Exception {
        if (openedStream != null) {
            if (bytes == null) {
                // 未缓冲流式响应不得依据 available() == 0 误判 EOF
                if (!closed) {
                    return openedStream;
                }
                openedStream = null;
            } else if (openedStream.available() > 0) {
                return openedStream;
            } else {
                openedStream = null;
            }
        }
        if (bytes != null) {
            openedStream = new ByteArrayInputStream(getByteArray());
        } else if (body == null) {
            openedStream = new ByteArrayInputStream(new byte[0]);
        } else {
            final InputStream rawStream = body.byteStream();
            if (isGzip) {
                final boolean[] actuallyGzip = new boolean[1];
                openedStream = GzipUtils.wrapGzipInputStreamIfMagic(rawStream, actuallyGzip);
                if (!actuallyGzip[0]) {
                    isGzip = false;
                }
            } else {
                openedStream = rawStream;
            }
        }
        return openedStream;
    }

    @Override
    public boolean isReceivedResponseData() {
        return body != null;
    }

    @Override
    public boolean bufferBytesUpTo(final int maxBytes) {
        if (bytes != null) {
            close();
            return true;
        }
        if (body == null || closed || maxBytes < 0) {
            close();
            return false;
        }
        if (!isGzip && contentLength > maxBytes) {
            close();
            return false;
        }
        try (InputStream rawIn = body.byteStream()) {
            final InputStream readStream;
            final boolean[] actuallyGzip = new boolean[1];
            if (isGzip) {
                readStream = GzipUtils.wrapGzipInputStreamIfMagic(rawIn, actuallyGzip);
            } else {
                readStream = rawIn;
            }
            try (InputStream managedStream = readStream) {
                final byte[] buffered = readBytesUpTo(managedStream, maxBytes);
                if (buffered == null) {
                    close();
                    return false;
                }
                this.bytes = buffered;
                this.bytesRead = true;
                if (isGzip) {
                    if (actuallyGzip[0]) {
                        this.bytesDecompressed = true;
                    } else {
                        this.isGzip = false;
                    }
                    this.contentLength = buffered.length;
                }
                close();
                return true;
            }
        } catch (Throwable ignored) {
            close();
            return false;
        }
    }

    @Override
    public byte[] getByteArray() throws Exception {
        if (bytes == null) {
            if (openedStream != null && !closed) {
                // 若此前已通过 getInputStream() 打开并完成魔数探测/包装，直接消费剩余流避免重复打开 body 或二次解压
                try {
                    bytesRead = true;
                    final byte[] consumed = IOUtils.toByteArray(openedStream);
                    bytes = consumed;
                    if (isGzip) {
                        bytesDecompressed = true;
                        contentLength = consumed.length;
                    }
                } finally {
                    close();
                }
            } else if (body == null || closed) {
                return null;
            } else {
                try {
                    bytesRead = true;
                    final byte[] rawBytes = body.bytes();
                    if (isGzip) {
                        if (rawBytes == null || rawBytes.length == 0) {
                            bytes = rawBytes == null ? new byte[0] : rawBytes;
                            bytesDecompressed = true;
                            contentLength = 0L;
                        } else if (GzipUtils.isGzipMagic(rawBytes)) {
                            final byte[] decompressed = GzipUtils.decompressGzipToByteArray(rawBytes);
                            bytes = decompressed;
                            bytesDecompressed = true;
                            contentLength = decompressed.length;
                        } else {
                            // 伪 GZIP 明文错误页按明文回退，不击穿构造器
                            isGzip = false;
                            bytes = rawBytes;
                            contentLength = rawBytes.length;
                        }
                    } else {
                        bytes = rawBytes;
                    }
                } finally {
                    close();
                }
            }
        }
        return bytes;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        // 先安全捕获并关闭 openedStream（确保流式 GZIPInputStream 释放原生 Inflater 堆外内存），再关闭底层 body
        final InputStream streamToClose = this.openedStream;
        this.openedStream = null;
        this.closed = true;
        RuntimeException primaryErr = null;
        if (streamToClose != null) {
            try {
                streamToClose.close();
            } catch (IOException ignored) {
            }
        }
        if (body != null) {
            try {
                body.close();
            } catch (Throwable th) {
                primaryErr = new ForestRuntimeException(th);
            }
        }
        if (primaryErr != null) {
            throw primaryErr;
        }
    }
    

}
