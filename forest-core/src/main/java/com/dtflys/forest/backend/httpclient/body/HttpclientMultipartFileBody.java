package com.dtflys.forest.backend.httpclient.body;

import com.dtflys.forest.handler.LifeCycleHandler;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.utils.ForestProgress;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.mime.content.FileBody;
import org.apache.http.util.Args;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;

/**
 * HttpClient后端的的对于文件类型的MultipartBody封装，主要用于文件上传以及上传时的进度监听
 * @author gongjun[jun.gong@thebeastshop.com]
 * @since 2020-08-02
 */
public class HttpclientMultipartFileBody extends FileBody {

    private final ForestRequest request;

    private final LifeCycleHandler handler;

    private final File file;

    private long contentLength = -1;

    private final long progressStep;


    public HttpclientMultipartFileBody(ForestRequest request, File file, ContentType contentType, String filename, LifeCycleHandler handler) {
        super(file, contentType, filename);
        this.request = request;
        this.file = file;
        this.handler = handler;
        this.progressStep = request.getProgressStep();
    }


    @Override
    public void writeTo(OutputStream out) throws IOException {
        Args.notNull(out, "Output stream");
        final long totalLength = contentLength < 0 ? (contentLength = getContentLength()) : contentLength;
        final ForestProgress progress = new ForestProgress(request, totalLength);
        // 每次 writeTo 使用局部进度状态，避免重试残留计数；先写后计并在 flush 成功后发送 done=true
        long writtenBytes = 0L;
        long currentStep = 0L;
        boolean begun = false;
        try (FileInputStream in = new FileInputStream(this.file)) {
            final byte[] tmp = new byte[4096];
            int len;
            while ((len = in.read(tmp)) != -1) {
                out.write(tmp, 0, len);
                if (len <= 0 || handler == null) {
                    continue;
                }
                writtenBytes += len;
                currentStep += len;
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
            out.flush();
            if (handler != null && ((totalLength >= 0 && writtenBytes == totalLength) || totalLength < 0)) {
                progress.setBegin(!begun);
                progress.setCurrentBytes(writtenBytes);
                progress.setDone(true);
                handler.handleProgress(request, progress);
            }
        }
    }
}
