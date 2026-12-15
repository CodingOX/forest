package com.dtflys.forest.backend.httpclient.response;

import com.dtflys.forest.backend.ContentType;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestRequestType;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.utils.GzipUtils;
import com.dtflys.forest.utils.ReflectUtils;
import com.dtflys.forest.utils.StringUtils;
import org.apache.commons.io.IOUtils;
import org.apache.http.*;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.conn.ConnectTimeoutException;
import org.apache.http.conn.ConnectionPoolTimeoutException;
import org.apache.http.util.EntityUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.PhantomReference;
import java.net.SocketTimeoutException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * @author gongjun[jun.gong@thebeastshop.com]
 * @since 2018-02-26 15:37
 */
public class HttpclientForestResponse extends ForestResponse {

    private final HttpResponse httpResponse;

    private volatile HttpEntity entity;

    private volatile byte[] bytes;

    private final Lock lock = new ReentrantLock();
    

    public HttpclientForestResponse(ForestRequest request, HttpResponse httpResponse, HttpEntity entity, Date requestTime, Date responseTime) {
        this(request, httpResponse, entity, requestTime, responseTime, true);
    }
    
    protected HttpclientForestResponse(ForestRequest request, HttpResponse httpResponse, HttpEntity entity, Date requestTime, Date responseTime, boolean autoClosable) {
        super(request, requestTime, responseTime, autoClosable);
        this.httpResponse = httpResponse;
        this.entity = entity;
        if (httpResponse != null) {
            setupHeaders();
            StatusLine statusLine = httpResponse.getStatusLine();
            this.statusCode = statusLine.getStatusCode();
            this.reasonPhrase = statusLine.getReasonPhrase();
            if (entity != null) {
                // 初始化响应内容长度（chunked 时为 -1），供流式/SSE 场景直接判断长度上限
                this.contentLength = entity.getContentLength();
                final Header type = entity.getContentType();
                if (type != null) {
                    this.contentType = new ContentType(type.getValue(), StandardCharsets.UTF_8);
                }
                // 先提取响应 Content-Encoding，再判定 GZIP 解压策略（顺序不可颠倒）
                setupContentEncoding();
                // 是否将 Response 数据按 GZIP 解压；开启解压时将压缩传输长度置为 -1 防止 DownloadLifeCycle 误判截断
                setupGzip();
                // 响应文本的字符串编码
                setupResponseCharset();
                final boolean responseStream = contentType != null ? contentType.isStream() : false;
                if (autoClosable && !request.isReceiveStream() && !responseStream) {
                    readContentAsString();
                }
            }
        } else {
            this.statusCode = -1;
        }
    }

    @Override
    public String getContent() {
        if (content == null) {
            lock.lock();
            try {
                if (content == null) {
                    setupContent();
                    if (entity != null && !isGzip && !bytesDecompressed) {
                        this.contentLength = entity.getContentLength();
                    } else if (content == null) {
                        this.content = "";
                    }
                }
            } finally {
                lock.unlock();
            }
        }
        return content;

    }

    private void setupContentEncoding() {
        final Header contentEncodingHeader = entity.getContentEncoding();
        if (contentEncodingHeader!= null) {
            this.contentEncoding = contentEncodingHeader.getValue();
        }
    }

    private void setupResponseCharset() {
        if (StringUtils.isNotBlank(request.getResponseEncode())) {
            this.charset = request.getResponseEncode();
        } else if (contentType != null) {
            this.charset = this.contentType.getCharset().name();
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

    private void setupContent() {
        if (content == null) {
            if (request.isReceiveStream()
                    || (contentType != null && contentType.canReadAsBinaryStream())) {
                final StringBuilder builder = new StringBuilder();
                builder.append("[stream content-type: ")
                        .append(contentType == null ? "undefined" : contentType);
                if (contentEncoding != null) {
                    builder.append("; encoding: ")
                            .append(contentEncoding);
                }
                builder.append("; length: ")
                        .append(contentLength)
                        .append("]");
                this.content = builder.toString();
            } else {
                content = readContentAsString();
            }
        }
    }

    /**
     * @author designer[19901753334@163.com]
     * @date 2021/12/8 23:51
     **/
    private void setupGzip() {
        // 仅当请求允许解压且响应 Content-Encoding 匹配 gzip/x-gzip 时才启用 GZIP 解压，普通响应不再误标 true
        this.isGzip = request != null
                && request.isDecompressResponseGzipEnabled()
                && GzipUtils.matchesGzipEncoding(this.contentEncoding, request.getDecompressResponseGzipEncoding());
        if (this.isGzip) {
            // 解压前传输层 Content-Length 为压缩后长度，置为 -1 避免 DownloadLifeCycle 按压缩长度校验解压后字节数误抛 EOFException
            this.contentLength = -1L;
        }
    }

    /**
     * @author designer[19901753334@163.com]
     * @date 2021/12/8 23:51
     **/
    private void setupHeaders() {
        if (httpResponse != null) {
            HeaderIterator it = httpResponse.headerIterator();
            if (it != null) {
                for (; it.hasNext(); ) {
                    Header header = it.nextHeader();
                    headers.addHeader(header.getName(), header.getValue());
                }
            }
        }
    }

    public HttpResponse getHttpResponse() {
        return httpResponse;
    }

    @Override
    public boolean isReceivedResponseData() {
        return entity != null || bytes != null;
    }

    private String readContentAsString() {
        try  {
            bytes = getByteArray();
            if (bytes == null) {
                return null;
            }
            return byteToString(bytes);
        } catch (IOException e) {
            throw new ForestRuntimeException(e);
        } finally {
            closed = true;
        }
    }

    @Override
    public InputStream getInputStream() throws Exception {
        if (openedStream != null) {
            if (bytes == null) {
                // 未缓冲流式响应不得以 available() == 0 误判 EOF，避免网络未就绪时重置进度或重读一次性实体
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
        } else if (entity == null) {
            // 204 / 304 / HEAD 等无响应体场景与 OkHttp3 保持一致，返回空流避免 NPE
            openedStream = new ByteArrayInputStream(new byte[0]);
        } else {
            final InputStream rawStream = entity.getContent();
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
    public boolean bufferBytesUpTo(final int maxBytes) {
        if (bytes != null) {
            close();
            return true;
        }
        if (entity == null || closed || maxBytes < 0) {
            close();
            return false;
        }
        final long declaredLength = entity.getContentLength();
        if (!isGzip && declaredLength > maxBytes) {
            // 超限错误体跳过 EntityUtils.consume 排空，直接关闭 CloseableHttpResponse 中止流并释放连接池名额
            entity = null;
            close();
            return false;
        }
        try (InputStream rawIn = entity.getContent()) {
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
                    entity = null;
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
            entity = null;
            close();
            return false;
        }
    }

    @Override
    public byte[] getByteArray() throws IOException {
        if (bytes == null) {
            if (openedStream != null && !closed) {
                // 若此前已通过 getInputStream() 打开并完成魔数探测/包装，直接消费剩余流避免重复读取一次性实体或二次解压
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
            } else if (entity == null) {
                return null;
            } else {
                try {
                    bytesRead = true;
                    final byte[] rawBytes = EntityUtils.toByteArray(entity);
                    if (isGzip) {
                        if (rawBytes == null || rawBytes.length == 0) {
                            bytes = rawBytes == null ? new byte[0] : rawBytes;
                            bytesDecompressed = true;
                            contentLength = 0L;
                        } else if (GzipUtils.isGzipMagic(rawBytes)) {
                            // 仅在完整解压成功后才发布缓存，损坏流直接抛出 IOException 不发布半成品
                            final byte[] decompressed = GzipUtils.decompressGzipToByteArray(rawBytes);
                            bytes = decompressed;
                            bytesDecompressed = true;
                            contentLength = decompressed.length;
                        } else {
                            // 伪 GZIP 明文响应（如网关 502 明文页保留了上游 Content-Encoding: gzip）按明文回退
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
        if (entity != null) {
            try {
                EntityUtils.consume(entity);
                entity = null;
            } catch (IOException ignored) {
            }
        }
        try {
            if (httpResponse instanceof CloseableHttpResponse) {
                ((CloseableHttpResponse) httpResponse).close();
            }
        } catch (IOException e) {
            throw new ForestRuntimeException(e);
        } finally {
            closed = true;
        }
        if (openedStream != null) {
            try {
                openedStream.close();
            } catch (IOException ignored) {
            } finally {
                openedStream = null;
            }
        }
    }

    @Override
    public void abortAndClose() {
        if (closed) {
            return;
        }
        // 失败/早退路径跳过 EntityUtils.consume，优先关闭底层 CloseableHttpResponse 中止连接，再清理输入流，避免排空未消费大文件
        this.entity = null;
        RuntimeException closeErr = null;
        try {
            if (httpResponse instanceof CloseableHttpResponse) {
                ((CloseableHttpResponse) httpResponse).close();
            }
        } catch (IOException e) {
            closeErr = new ForestRuntimeException(e);
        } finally {
            closed = true;
        }
        if (openedStream != null) {
            try {
                openedStream.close();
            } catch (IOException ignored) {
            } finally {
                openedStream = null;
            }
        }
        if (closeErr != null) {
            throw closeErr;
        }
    }

    @Override
    public boolean isTimeout() {
        if (noException()) {
            return false;
        }
        return hasCauseOfType(
                exception,
                SocketTimeoutException.class,
                ConnectionPoolTimeoutException.class,
                ConnectTimeoutException.class);
    }
}
