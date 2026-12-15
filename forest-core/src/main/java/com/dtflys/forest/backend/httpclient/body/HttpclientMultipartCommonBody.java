package com.dtflys.forest.backend.httpclient.body;

import com.dtflys.forest.handler.LifeCycleHandler;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.multipart.ForestMultipart;
import com.dtflys.forest.utils.ForestProgress;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.mime.content.AbstractContentBody;
import org.apache.http.util.Args;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * HttpClient后端通用类型的MultipartBody封装，主要用于文件上传以及上传时的进度监听
 * @author gongjun[jun.gong@thebeastshop.com]
 * @since 2020-08-02
 */
public class HttpclientMultipartCommonBody extends AbstractContentBody {

    private final ForestRequest request;

    private final LifeCycleHandler handler;

    private final ForestMultipart multipart;

    private final String filename;

    private long contentLength = -1;

    private final long progressStep;

    private final AtomicBoolean consumed = new AtomicBoolean(false);


    public HttpclientMultipartCommonBody(ForestRequest request, ForestMultipart multipart, ContentType contentType, String filename, LifeCycleHandler handler) {
        super(contentType);
        this.request = request;
        this.multipart = multipart;
        this.filename = filename != null ? filename : multipart.getOriginalFileName();
        this.handler = handler;
        this.progressStep = request.getProgressStep();
    }

    @Override
    public String getTransferEncoding() {
        return "binary";
    }

    @Override
    public long getContentLength() {
        return multipart.getSize();
    }

    public InputStream getInputStream() {
        return multipart.getInputStream();
    }

    @Override
    public String getFilename() {
        return filename;
    }

    @Override
    public void writeTo(OutputStream out) throws IOException {
        Args.notNull(out, "Output stream");
        if (!multipart.isRepeatable()) {
            if (!consumed.compareAndSet(false, true)) {
                throw new IOException("One-shot multipart input stream has already been consumed");
            }
            if (request != null) {
                // 一旦不可重放流开始写入线缆，即锁定 Forest 重试护栏禁止二次重发
                request.setOneShotBodyConsumed(true);
            }
        }
        final long totalLength = contentLength < 0 ? (contentLength = getContentLength()) : contentLength;
        final ForestProgress progress = new ForestProgress(request, totalLength);
        long writtenBytes = 0L;
        long currentStep = 0L;
        boolean begun = false;
        try (InputStream in = getInputStream()) {
            if (in != null) {
                final byte[] tmp = new byte[4096];
                int len;
                while ((len = in.read(tmp)) != -1) {
                    // 先完成底层输出流写入，再累加进度，防止写失败时误报进度
                    out.write(tmp, 0, len);
                    if (len <= 0 || handler == null) {
                        continue;
                    }
                    writtenBytes += len;
                    currentStep += len;
                    // 支持已知长度中间进度与未知长度（totalLength < 0）流式进度
                    if (totalLength < 0 || writtenBytes < totalLength) {
                        if (progressStep <= 0) {
                            currentStep = 0L;
                            progress.setBegin(!begun);
                            begun = true;
                            progress.setCurrentBytes(writtenBytes);
                            progress.setDone(false);
                            handler.handleProgress(request, progress);
                        } else {
                            while (currentStep >= progressStep) {
                                currentStep -= progressStep;
                                progress.setBegin(!begun);
                                begun = true;
                                progress.setCurrentBytes(writtenBytes);
                                progress.setDone(false);
                                handler.handleProgress(request, progress);
                            }
                        }
                    }
                }
            }
            out.flush();
            // 仅在全部流数据写完并 flush 成功后触发 done=true（涵盖 0 字节体与未知长度流）
            if (handler != null && ((totalLength >= 0 && writtenBytes == totalLength) || totalLength < 0)) {
                progress.setBegin(!begun);
                progress.setCurrentBytes(writtenBytes);
                progress.setDone(true);
                handler.handleProgress(request, progress);
            }
        }
    }
}
