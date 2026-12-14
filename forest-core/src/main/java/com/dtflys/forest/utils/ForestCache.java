package com.dtflys.forest.utils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * 线程安全的有界 LRU 缓存实现
 * <p>使用 {@link ReentrantLock} 代替 Hutool LRUCache，避免高并发场景下的淘汰竞态导致返回 null，
 * 同时兼容 JDK 21 虚拟线程（避免 synchronized 引发的 Pinning 问题）</p>
 */
public class ForestCache<K, V> {

    private final long expireAfterAccessMillis;

    private final ReentrantLock lock = new ReentrantLock();

    private final LinkedHashMap<K, CacheEntry<V>> lruMap;

    private static final class CacheEntry<V> {
        final V value;
        long lastAccessMillis;

        CacheEntry(V value, long nowMillis) {
            this.value = value;
            this.lastAccessMillis = nowMillis;
        }
    }

    public ForestCache(long maxSize, Duration expireAfterAccess) {
        this(maxSize, expireAfterAccess.toMillis(), TimeUnit.MILLISECONDS);
    }

    public ForestCache(long maxSize, long expireAfterAccess, TimeUnit timeUnit) {
        final int capacity = (int) Math.max(1L, maxSize);
        this.expireAfterAccessMillis = expireAfterAccess > 0 ? timeUnit.toMillis(expireAfterAccess) : 0L;
        this.lruMap = new LinkedHashMap<K, CacheEntry<V>>(Math.min(capacity, 64), 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, CacheEntry<V>> eldest) {
                return size() > capacity;
            }
        };
    }

    public ForestCache(long maxSize) {
        this(maxSize, 0L, TimeUnit.MILLISECONDS);
    }

    private boolean isExpired(CacheEntry<V> entry, long nowMillis) {
        return expireAfterAccessMillis > 0L && (nowMillis - entry.lastAccessMillis) > expireAfterAccessMillis;
    }

    private void purgeExpiredLocked(long nowMillis) {
        if (expireAfterAccessMillis <= 0L) {
            return;
        }
        Iterator<Map.Entry<K, CacheEntry<V>>> it = lruMap.entrySet().iterator();
        while (it.hasNext()) {
            if (isExpired(it.next().getValue(), nowMillis)) {
                it.remove();
            }
        }
    }

    public int size() {
        lock.lock();
        try {
            purgeExpiredLocked(System.currentTimeMillis());
            return lruMap.size();
        } finally {
            lock.unlock();
        }
    }

    public boolean isEmpty() {
        return size() == 0;
    }

    public boolean containsKey(K key) {
        return get(key) != null;
    }

    public V get(K key) {
        if (key == null) {
            return null;
        }
        lock.lock();
        try {
            final CacheEntry<V> entry = lruMap.get(key);
            if (entry == null) {
                return null;
            }
            final long now = System.currentTimeMillis();
            if (isExpired(entry, now)) {
                lruMap.remove(key);
                return null;
            }
            entry.lastAccessMillis = now;
            return entry.value;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 读取缓存，未命中时通过 supplier 计算并写入缓存；保证 supplier 返回非 null 时绝不因并发竞态返回 null
     */
    public V get(K key, Supplier<? extends V> supplier) {
        if (key == null) {
            return supplier == null ? null : supplier.get();
        }
        final V cached = get(key);
        if (cached != null) {
            return cached;
        }
        if (supplier == null) {
            return null;
        }
        final V computed = supplier.get();
        if (computed == null) {
            return null;
        }
        lock.lock();
        try {
            final long now = System.currentTimeMillis();
            final CacheEntry<V> existing = lruMap.get(key);
            if (existing != null && !isExpired(existing, now)) {
                existing.lastAccessMillis = now;
                return existing.value;
            }
            lruMap.put(key, new CacheEntry<>(computed, now));
            return computed;
        } finally {
            lock.unlock();
        }
    }

    public void put(K key, V value) {
        if (key == null) {
            return;
        }
        lock.lock();
        try {
            if (value == null) {
                lruMap.remove(key);
            } else {
                lruMap.put(key, new CacheEntry<>(value, System.currentTimeMillis()));
            }
        } finally {
            lock.unlock();
        }
    }

    public void putAll(Map<? extends K, ? extends V> m) {
        if (m == null || m.isEmpty()) {
            return;
        }
        lock.lock();
        try {
            final long now = System.currentTimeMillis();
            for (Map.Entry<? extends K, ? extends V> entry : m.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    lruMap.put(entry.getKey(), new CacheEntry<>(entry.getValue(), now));
                }
            }
        } finally {
            lock.unlock();
        }
    }

    public void clear() {
        lock.lock();
        try {
            lruMap.clear();
        } finally {
            lock.unlock();
        }
    }

    public Map<K, V> toMap() {
        lock.lock();
        try {
            final long now = System.currentTimeMillis();
            purgeExpiredLocked(now);
            final Map<K, V> map = new HashMap<>(lruMap.size());
            for (Map.Entry<K, CacheEntry<V>> entry : lruMap.entrySet()) {
                map.put(entry.getKey(), entry.getValue().value);
            }
            return map;
        } finally {
            lock.unlock();
        }
    }

    public Set<K> keySet() {
        lock.lock();
        try {
            purgeExpiredLocked(System.currentTimeMillis());
            return new HashSet<>(lruMap.keySet());
        } finally {
            lock.unlock();
        }
    }

    public Collection<V> values() {
        lock.lock();
        try {
            purgeExpiredLocked(System.currentTimeMillis());
            final Collection<V> values = new ArrayList<>(lruMap.size());
            for (CacheEntry<V> entry : lruMap.values()) {
                values.add(entry.value);
            }
            return values;
        } finally {
            lock.unlock();
        }
    }

}
