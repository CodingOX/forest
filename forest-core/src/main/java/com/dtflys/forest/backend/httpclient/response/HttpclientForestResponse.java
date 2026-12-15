package com.dtflys.forest.backend.httpclient.response;

import com.dtflys.forest.backend.ContentType;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestRequestType;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.utils.GzipUtils;
import com.dtflys.forest.utils.ReflectUtils;
import com.dtflys.forest.utils.StringUtils;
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
                //是否将Response数据按GZIP来解压
                setupGzip();
                //响应消息的编码格式: gzip...
                setupContentEncoding();
                //响应文本的字符串编码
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
                    if (entity != null) {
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
        //响应消息的编码格式: gzip...
        if(this.contentEncoding != null && !request.isDecompressResponseGzipEnabled()){
            isGzip = GzipUtils.isGzip(contentEncoding);
        } else {
            isGzip = true;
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
            openedStream = entity.getContent();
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
        if (declaredLength > maxBytes) {
            // 超限错误体跳过 EntityUtils.consume 排空，直接关闭 CloseableHttpResponse 中止流并释放连接池名额
            entity = null;
            close();
            return false;
        }
        try (InputStream in = entity.getContent()) {
            final byte[] buffered = readBytesUpTo(in, maxBytes);
            if (buffered == null) {
                entity = null;
                close();
                return false;
            }
            this.bytes = buffered;
            this.bytesRead = true;
            close();
            return true;
        } catch (Throwable ignored) {
            entity = null;
            close();
            return false;
        }
    }

    @Override
    public byte[] getByteArray() throws IOException {
        if (bytes == null) {
            if (entity == null) {
                return null;
            } else {
                try {
                    bytesRead = true;
                    bytes = EntityUtils.toByteArray(entity);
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
        return exception instanceof SocketTimeoutException ||
                exception instanceof ConnectionPoolTimeoutException ||
                exception instanceof ConnectTimeoutException;
    }
}
