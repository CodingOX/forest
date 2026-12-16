package com.dtflys.forest.interceptor;

import com.dtflys.forest.callback.RetryWhen;
import com.dtflys.forest.converter.ForestEncoder;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestCookies;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.http.UnclosedResponse;
import com.dtflys.forest.reflection.ForestMethod;
import com.dtflys.forest.utils.ForestProgress;

import java.util.AbstractList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.ListIterator;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * 拦截器调用链
 *
 * @author gongjun[jun.gong@thebeastshop.com]
 * @since 2017-05-12 18:30
 */
public class InterceptorChain implements Interceptor {

    private final TrackedLinkedList interceptors = new TrackedLinkedList();

    /**
     * 拦截器遍历只读快照与对应版本，防止回调期动态添加或外部改链表引发 ConcurrentModificationException
     */
    private volatile Interceptor[] snapshot = new Interceptor[0];
    private volatile long snapshotVersion = 0L;

    private final class TrackedLinkedList extends LinkedList<Interceptor> {
        private static final long serialVersionUID = 1L;
        private volatile long mutationSeq = 0L;

        private void markMutated() {
            mutationSeq++;
            snapshot = null;
        }

        long currentVersion() {
            return (((long) modCount) << 32) ^ (mutationSeq & 0xFFFFFFFFL);
        }

        void addOrdered(Interceptor interceptor) {
            final int order = interceptor.getOrder();
            if (isEmpty() || getLast().getOrder() <= order) {
                super.addLast(interceptor);
            } else {
                int insertIdx = 0;
                for (Interceptor existing : this) {
                    if (Integer.compare(existing.getOrder(), order) > 0) {
                        break;
                    }
                    insertIdx++;
                }
                super.add(insertIdx, interceptor);
            }
            markMutated();
        }

        @Override
        public boolean add(Interceptor interceptor) {
            synchronized (InterceptorChain.this) {
                final boolean ret = super.add(interceptor);
                markMutated();
                return ret;
            }
        }

        @Override
        public void add(int index, Interceptor element) {
            synchronized (InterceptorChain.this) {
                super.add(index, element);
                markMutated();
            }
        }

        @Override
        public void addFirst(Interceptor interceptor) {
            synchronized (InterceptorChain.this) {
                super.addFirst(interceptor);
                markMutated();
            }
        }

        @Override
        public void addLast(Interceptor interceptor) {
            synchronized (InterceptorChain.this) {
                super.addLast(interceptor);
                markMutated();
            }
        }

        @Override
        public boolean addAll(Collection<? extends Interceptor> c) {
            synchronized (InterceptorChain.this) {
                final boolean ret = super.addAll(c);
                if (ret) {
                    markMutated();
                }
                return ret;
            }
        }

        @Override
        public boolean addAll(int index, Collection<? extends Interceptor> c) {
            synchronized (InterceptorChain.this) {
                final boolean ret = super.addAll(index, c);
                if (ret) {
                    markMutated();
                }
                return ret;
            }
        }

        @Override
        public Interceptor set(int index, Interceptor element) {
            synchronized (InterceptorChain.this) {
                final Interceptor prev = super.set(index, element);
                markMutated();
                return prev;
            }
        }

        @Override
        public Interceptor remove(int index) {
            synchronized (InterceptorChain.this) {
                final Interceptor prev = super.remove(index);
                markMutated();
                return prev;
            }
        }

        @Override
        public boolean remove(Object o) {
            synchronized (InterceptorChain.this) {
                final boolean ret = super.remove(o);
                if (ret) {
                    markMutated();
                }
                return ret;
            }
        }

        @Override
        public Interceptor removeFirst() {
            synchronized (InterceptorChain.this) {
                final Interceptor prev = super.removeFirst();
                markMutated();
                return prev;
            }
        }

        @Override
        public Interceptor removeLast() {
            synchronized (InterceptorChain.this) {
                final Interceptor prev = super.removeLast();
                markMutated();
                return prev;
            }
        }

        @Override
        public boolean removeAll(Collection<?> c) {
            synchronized (InterceptorChain.this) {
                final boolean ret = super.removeAll(c);
                if (ret) {
                    markMutated();
                }
                return ret;
            }
        }

        @Override
        public boolean retainAll(Collection<?> c) {
            synchronized (InterceptorChain.this) {
                final boolean ret = super.retainAll(c);
                if (ret) {
                    markMutated();
                }
                return ret;
            }
        }

        @Override
        public boolean removeIf(Predicate<? super Interceptor> filter) {
            synchronized (InterceptorChain.this) {
                final boolean ret = super.removeIf(filter);
                if (ret) {
                    markMutated();
                }
                return ret;
            }
        }

        @Override
        public void replaceAll(UnaryOperator<Interceptor> operator) {
            synchronized (InterceptorChain.this) {
                super.replaceAll(operator);
                markMutated();
            }
        }

        @Override
        public void sort(Comparator<? super Interceptor> c) {
            synchronized (InterceptorChain.this) {
                super.sort(c);
                markMutated();
            }
        }

        @Override
        public void clear() {
            synchronized (InterceptorChain.this) {
                super.clear();
                markMutated();
            }
        }

        @Override
        public Iterator<Interceptor> iterator() {
            return listIterator(0);
        }

        @Override
        public ListIterator<Interceptor> listIterator() {
            return listIterator(0);
        }

        @Override
        public ListIterator<Interceptor> listIterator(int index) {
            final ListIterator<Interceptor> delegate = super.listIterator(index);
            return new ListIterator<Interceptor>() {
                @Override
                public boolean hasNext() {
                    return delegate.hasNext();
                }

                @Override
                public Interceptor next() {
                    return delegate.next();
                }

                @Override
                public boolean hasPrevious() {
                    return delegate.hasPrevious();
                }

                @Override
                public Interceptor previous() {
                    return delegate.previous();
                }

                @Override
                public int nextIndex() {
                    return delegate.nextIndex();
                }

                @Override
                public int previousIndex() {
                    return delegate.previousIndex();
                }

                @Override
                public void remove() {
                    synchronized (InterceptorChain.this) {
                        delegate.remove();
                        markMutated();
                    }
                }

                @Override
                public void set(Interceptor interceptor) {
                    synchronized (InterceptorChain.this) {
                        delegate.set(interceptor);
                        markMutated();
                    }
                }

                @Override
                public void add(Interceptor interceptor) {
                    synchronized (InterceptorChain.this) {
                        delegate.add(interceptor);
                        markMutated();
                    }
                }
            };
        }

        @Override
        public Iterator<Interceptor> descendingIterator() {
            final Iterator<Interceptor> delegate = super.descendingIterator();
            return new Iterator<Interceptor>() {
                @Override
                public boolean hasNext() {
                    return delegate.hasNext();
                }

                @Override
                public Interceptor next() {
                    return delegate.next();
                }

                @Override
                public void remove() {
                    synchronized (InterceptorChain.this) {
                        delegate.remove();
                        markMutated();
                    }
                }
            };
        }

        @Override
        public List<Interceptor> subList(int fromIndex, int toIndex) {
            final List<Interceptor> delegate = super.subList(fromIndex, toIndex);
            return new AbstractList<Interceptor>() {
                @Override
                public Interceptor get(int index) {
                    return delegate.get(index);
                }

                @Override
                public int size() {
                    return delegate.size();
                }

                @Override
                public Interceptor set(int index, Interceptor element) {
                    synchronized (InterceptorChain.this) {
                        final Interceptor prev = delegate.set(index, element);
                        markMutated();
                        return prev;
                    }
                }

                @Override
                public void add(int index, Interceptor element) {
                    synchronized (InterceptorChain.this) {
                        delegate.add(index, element);
                        markMutated();
                    }
                }

                @Override
                public Interceptor remove(int index) {
                    synchronized (InterceptorChain.this) {
                        final Interceptor prev = delegate.remove(index);
                        markMutated();
                        return prev;
                    }
                }
            };
        }
    }

    public synchronized InterceptorChain addInterceptor(Interceptor interceptor) {
        if (interceptor == null) {
            return this;
        }
        interceptors.addOrdered(interceptor);
        return this;
    }

    /**
     * 获取当前拦截器链的不可变只读数组快照（线程安全且无遍历并发修改风险）
     *
     * @return 按 {@link Interceptor#getOrder()} 稳定排好序的只读快照数组
     */
    public Interceptor[] getInterceptorSnapshot() {
        final Interceptor[] cached = this.snapshot;
        if (cached != null && this.snapshotVersion == interceptors.currentVersion()) {
            return cached;
        }
        synchronized (this) {
            final long currentVer = interceptors.currentVersion();
            if (this.snapshot == null || this.snapshotVersion != currentVer) {
                this.snapshot = interceptors.toArray(new Interceptor[0]);
                this.snapshotVersion = currentVer;
            }
            return this.snapshot;
        }
    }

    public int getInterceptorSize() {
        return interceptors.size();
    }

    @Override
    public void onInvokeMethod(ForestRequest request, ForestMethod method, Object[] args) {
        for (Interceptor item : getInterceptorSnapshot()) {
            item.onInvokeMethod(request, method, args);
        }
    }


    @Override
    public boolean beforeExecute(ForestRequest request) {
        for (Interceptor item : getInterceptorSnapshot()) {
            final boolean result = item.beforeExecute(request);
            if (!result) {
                return false;
            }
        }
        return true;
    }

    @Override
    public byte[] onBodyEncode(ForestRequest request, ForestEncoder encoder, byte[] encodedData) {
        byte[] ret = encodedData;
        for (Interceptor item : getInterceptorSnapshot()) {
            ret = item.onBodyEncode(request, encoder, ret);
        }
        return ret;
    }

    @Override
    public ResponseResult onResponse(ForestRequest request, ForestResponse response) {
        for (Interceptor item : getInterceptorSnapshot()) {
            final ResponseResult result = item.onResponse(request, response);
            if (result != null
                    && (ResponseResultStatus.ERROR.equals(result.getStatus())
                    || ResponseResultStatus.SUCCESS.equals(result.getStatus()))) {
                return result;
            }
        }
        return proceed();
    }

    @Override
    public void onSuccess(Object data, ForestRequest request, ForestResponse response) {
        for (Interceptor item : getInterceptorSnapshot()) {
            if (item instanceof ForestInterceptor) {
                item.onSuccess(null, request, response);
            } else if (response instanceof UnclosedResponse) {
                item.onSuccess(null, request, response);
            } else {
                if (response != null) {
                    data = response.getResult();
                }
                item.onSuccess(data, request, response);
            }
        }
    }

    @Override
    public void onRetry(ForestRequest request, ForestResponse response) {
        for (Interceptor item : getInterceptorSnapshot()) {
            item.onRetry(request, response);
        }
    }

    @Override
    public void onError(ForestRuntimeException ex, ForestRequest request, ForestResponse response) {
        for (Interceptor item : getInterceptorSnapshot()) {
            item.onError(ex, request, response);
        }
    }

    @Override
    public void onCanceled(ForestRequest request, ForestResponse response) {
        for (Interceptor item : getInterceptorSnapshot()) {
            item.onCanceled(request, response);
        }
    }

    @Override
    public void onRedirection(ForestRequest redirectReq, ForestRequest prevReq, ForestResponse prevRes) {
        for (Interceptor item : getInterceptorSnapshot()) {
            item.onRedirection(redirectReq, prevReq, prevRes);
        }
    }

    @Override
    public void onProgress(ForestProgress progress) {
        for (Interceptor item : getInterceptorSnapshot()) {
            item.onProgress(progress);
        }
    }

    @Override
    public void onLoadCookie(ForestRequest request, ForestCookies cookies) {
        for (Interceptor item : getInterceptorSnapshot()) {
            item.onLoadCookie(request, cookies);
        }
    }

    @Override
    public void onSaveCookie(ForestRequest request, ForestCookies cookies) {
        for (Interceptor item : getInterceptorSnapshot()) {
            item.onSaveCookie(request, cookies);
        }
    }

    @Override
    public void afterExecute(ForestRequest request, ForestResponse response) {
        for (Interceptor item : getInterceptorSnapshot()) {
            item.afterExecute(request, response);
        }
    }

    public LinkedList<Interceptor> getInterceptors() {
        return interceptors;
    }
}
