package com.dtflys.forest.utils;

import com.dtflys.forest.http.ForestRequest;

public class ForestProgress {

    private final ForestRequest request;

    private long currentBytes;

    private final long totalBytes;

    private boolean isBegin;

    private boolean isDone;

    public ForestProgress(ForestRequest request, long totalBytes) {
        this.request = request;
        this.totalBytes = totalBytes;
    }

    public ForestRequest getRequest() {
        return request;
    }

    public void setCurrentBytes(long currentBytes) {
        this.currentBytes = currentBytes;
    }

    public long getCurrentBytes() {
        return currentBytes;
    }


    public long getTotalBytes() {
        return totalBytes;
    }

    public double getRate() {
        if (totalBytes < 0) {
            return 0;
        }
        // 空文件（totalBytes == 0）避免 0/0 产生 NaN：完成态返回 1.0，未完成返回 0.0
        if (totalBytes == 0) {
            return isDone ? 1.0 : 0.0;
        }
        return currentBytes * 1.0F / totalBytes;
    }

    public boolean isBegin() {
        return isBegin;
    }

    public void setBegin(boolean begin) {
        isBegin = begin;
    }

    public void setDone(boolean done) {
        isDone = done;
    }

    public boolean isDone() {
        return isDone;
    }

}
