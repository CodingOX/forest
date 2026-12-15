/*
 * The MIT License (MIT)
 *
 * Copyright (c) 2016 Jun Gong
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package com.dtflys.forest.http;

import com.dtflys.forest.reflection.ForestVariable;
import com.dtflys.forest.utils.StringUtils;

import java.util.*;

/**
 * Forest请求头Map
 * <p>该类负责批量管理在Forest请求中所有的请求头信息</p>
 *
 * @author gongjun[jun.gong@thebeastshop.com]
 * @since 2020-08-11 12:45
 */
public class ForestHeaderMap implements Map<String, String>, Cloneable {

    protected final List<ForestHeader> headers;

    protected ForestCookieHeader cookieHeader = null;

    protected final List<ForestCookie> requestCookies = new LinkedList<>();

    protected final HasURL hasURL;

    public ForestHeaderMap(List<ForestHeader> headers, HasURL hasURL) {
        this.headers = headers;
        this.hasURL = hasURL;
    }

    public ForestHeaderMap(HasURL hasURL) {
        this.headers = new LinkedList<>();
        this.hasURL = hasURL;
    }

    /**
     * 获取本请求头集合的大小
     * @return 本请求头集合的大小
     */
    @Override
    public int size() {
        return headers.size();
    }

    @Override
    public boolean isEmpty() {
        return size() == 0;
    }

    public HasURL getHasURL() {
        return hasURL;
    }

    @Override
    public boolean containsKey(Object key) {
        if (key == null) {
            return false;
        }
        final String name = key.toString();
        for (ForestHeader header : headers) {
            if (header.getName().equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean containsValue(Object value) {
        for (ForestHeader header : headers) {
            final Object headerVal = header.getValue();
            if (headerVal == null) {
                if (value == null) {
                    return true;
                }
                continue;
            }
            if (headerVal.equals(value)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String get(Object key) {
        if (key == null) {
            return null;
        }
        final String name = key.toString();
        final ForestHeader header = getHeader(name);
        if (header == null) {
            return null;
        }
        return header.getValue();
    }


    @Override
    public String put(String key, String value) {
        final ForestHeader header = getHeader(key);
        if (header != null) {
            if (header instanceof ForestCookieHeader) {
                headers.remove(header);
                cookieHeader = null;
                this.addHeader(key, value);
            } else if (header instanceof SimpleHeader) {
                ((SimpleHeader) header).setValue(value);
            } else {
                this.remove(header);
                this.addHeader(key, value);
            }
        } else if ("Cookie".equalsIgnoreCase(key) || "Set-Cookie".equalsIgnoreCase(key)) {
            this.addHeader(key, value);
        } else {
            final ForestHeader newHeader = new SimpleHeader(hasURL, key, ForestVariable.create(value));
            addHeader(newHeader);
        }
        return value;
    }

    /**
     * 根据请求头的名称删除请求头
     *
     * @param key 请求头名称
     * @return 被删除的请求头的值
     */
    @Override
    public String remove(Object key) {
        if (key == null) {
            return null;
        }
        final String name = key.toString();
        for (int i = headers.size() - 1; i >= 0; i--) {
            final ForestHeader header = headers.get(i);
            if (header.getName().equalsIgnoreCase(name)) {
                final ForestHeader removedHeader = headers.remove(i);
                if (removedHeader == cookieHeader) {
                    cookieHeader = null;
                }
                return removedHeader.getValue();
            }
        }
        return null;
    }

    @Override
    public void putAll(Map<? extends String, ? extends String> m) {
        if (m == null) {
            return;
        }
        for (Entry<? extends String, ? extends String> entry : m.entrySet()) {
            final String name = entry.getKey();
            final String value = entry.getValue();
            put(name, value);
        }
    }

    @Override
    public void clear() {
        headers.clear();
        cookieHeader = null;
    }

    @Override
    public Set<String> keySet() {
        final Set<String> set = new HashSet<>();
        for (ForestHeader header : headers) {
            set.add(header.getName());
        }
        return set;
    }

    public List<ForestHeader> allHeaders() {
        return Collections.unmodifiableList(headers);
    }

    @Override
    public Collection<String> values() {
        final List<String> list = new ArrayList<>();
        for (ForestHeader header : headers) {
            final String val = header.getValue();
            if (val != null) {
                list.add(val);
            }
        }
        return list;
    }

    @Override
    public Set<Entry<String, String>> entrySet() {
        final Set<Entry<String, String>> set = new HashSet<>();
        for (ForestHeader header : headers) {
            Entry<String, String> entry = new Entry<String, String>() {

                @Override
                public String getKey() {
                    return header.getName();
                }

                @Override
                public String getValue() {
                    return header.getValue();
                }

                @Override
                public String setValue(String value) {
                    final String oldValue = header.getValue();
                    header.setValue(value);
                    return oldValue;
                }
            };
            set.add(entry);
        }
        return set;
    }

    /**
     * 根据请求头名称获取请求头的值
     * @param name 请求头名称
     * @return 请求头的值
     */
    public String getValue(String name) {
        final ForestHeader header = getHeader(name);
        if (header != null) {
            return header.getValue();
        }
        return null;
    }

    /**
     * 根据请求头名称获取请求头的值列表
     * @param name 请求头名称
     * @return 请求头的值列表
     */
    public List<String> getValues(String name) {
        final List<String> results = new ArrayList<>(2);
        for (ForestHeader header : headers) {
            if (header.getName().equalsIgnoreCase(name)) {
                results.add(header.getValue());
            }
        }
        return Collections.unmodifiableList(results);
    }

    /**
     * 根据请求头名称获取请求头对象
     *
     * @param name 请求头名称
     * @return 请求头对象，{@link ForestHeader}类实例
     */
    public ForestHeader getHeader(String name) {
        for (ForestHeader header : headers) {
            if (header.getName().equalsIgnoreCase(name)) {
                return header;
            }
        }
        return null;
    }


    /**
     * 获取Set-Cookie头中的Cookie列表
     *
     * @return {@link ForestCookie}对象列表
     * @since 1.5.23
     */
    public List<ForestCookie> getSetCookies() {
        final List<ForestCookie> list = new ArrayList<>();
        for (ForestHeader header : headers) {
            if (header instanceof ForestSetCookieHeader) {
                list.add(((ForestSetCookieHeader) header).getCookie());
            }
        }
        return list;
    }


    /**
     * 根据Set-Cookie头的Cookie名称获取Cookie
     *
     * @param name Cookie名称
     * @return {@link ForestCookie}对象实例
     * @since 1.5.23
     */
    public ForestCookie getSetCookie(String name) {
        if (name == null) {
            return null;
        }
        for (ForestHeader header : headers) {
            if (header instanceof ForestSetCookieHeader) {
                final ForestCookie cookie = ((ForestSetCookieHeader) header).getCookie();
                if (cookie != null && name.equals(cookie.getName())) {
                    return cookie;
                }
            }
        }
        return null;
    }


    /**
     * 根据请求头名称获取请求头对象列表
     * @param name 请求头名称
     * @return 请求头对象列表，列表项为{@link ForestHeader}类实例
     */
    public List<ForestHeader> getHeaders(String name) {
        final List<ForestHeader> results = new ArrayList<>(2);
        for (ForestHeader header : headers) {
            if (header.getName().equalsIgnoreCase(name)) {
                results.add(header);
            }
        }
        return results;
    }

    /**
     * 获取所有请求头的名称列表
     * @return 所有请求头的名称列表
     */
    public List<String> names() {
        final List<String> results = new ArrayList<>(headers.size());
        for (ForestHeader header : headers) {
            results.add(header.getName());
        }
        return Collections.unmodifiableList(results);
    }

    /**
     * 获取所有请求头的值
     * @return 所有请求头的值列表
     */
    public List<String> getValues() {
        final List<String> results = new ArrayList<>(headers.size());
        for (ForestHeader header : headers) {
            results.add(header.getValue());
        }
        return Collections.unmodifiableList(results);
    }

    /**
     * 添加请求头
     * @param header 请求头对象
     */
    public void addHeader(ForestHeader header) {
        if (header instanceof ForestCookieHeader) {
            final ForestCookieHeader incoming = (ForestCookieHeader) header;
            if (this.cookieHeader == null) {
                this.cookieHeader = incoming;
                headers.add(incoming);
            } else if (this.cookieHeader == incoming) {
                // 兼容 addCookie 先赋值 cookieHeader 再调 addHeader(cookieHeader) 的调用顺序，避免自合并漏入表
                if (!headers.contains(incoming)) {
                    headers.add(incoming);
                }
            } else {
                for (ForestCookie cookie : incoming.getCookies()) {
                    this.cookieHeader.addCookie(cookie, false);
                }
            }
            return;
        }
        headers.add(header);
    }

    /**
     * 添加请求头
     * @param name 请求头名称
     * @param value 请求头的值
     */
    public void addHeader(String name, String value) {
        if ("Cookie".equalsIgnoreCase(name)) {
            final ForestCookies cookies = ForestCookies.parse(value);
            if (cookies.size() > 0) {
                addCookies(cookies);
            } else if (StringUtils.isNotBlank(value)) {
                // 非标准 Cookie 头（无有效 k=v 对时）原样保留，避免静默丢弃用户显式传入的 Header
                addHeader(new SimpleHeader(hasURL, name, ForestVariable.create(value)));
            }
        } else if ("Set-Cookie".equalsIgnoreCase(name)) {
            final ForestURL url = hasURL != null ? hasURL.url() : null;
            final ForestCookie cookie = ForestCookie.parse(url, System.currentTimeMillis(), value);
            if (cookie != null) {
                final ForestSetCookieHeader cookieHeader = ForestSetCookieHeader.fromSetCookie(hasURL, cookie);
                addHeader(cookieHeader);
            }
        } else {
            addHeader(new SimpleHeader(hasURL, name, ForestVariable.create(value)));
        }
    }

    public void addHeader(String name, Lazy<?> value) {
        addHeader(new LazyHeader(this, name, value));
    }

    /**
     * 添加Cookie头 (默认严格匹配)
     *
     * @param cookie {@link ForestCookie}对象实例
     * @since 1.5.23
     */
    public void addCookie(ForestCookie cookie) {
        addCookie(cookie, true);
    }

    /**
     * 添加Cookie头
     *
     * @param cookie {@link ForestCookie}对象实例
     * @param strict 是否严格匹配（只有匹配域名，以及没过期的 Cookie 才能添加）
     * @since 1.5.25
     */
    public void addCookie(ForestCookie cookie, boolean strict) {
        if (cookie == null) {
            return;
        }
        if (cookieHeader == null) {
            final ForestCookieHeader cookieHeaderTmp = new ForestCookieHeader(hasURL);
            if (cookieHeaderTmp.addCookie(cookie, strict)) {
                cookieHeader = cookieHeaderTmp;
                addHeader(cookieHeader);
            }
        } else {
            cookieHeader.addCookie(cookie, strict);
        }
    }


    /**
     * 批量添加Cookie头 (默认严格匹配)
     *
     * @param cookies {@link ForestCookie}对象列表
     * @since 1.5.23
     */
    public void addCookies(List<ForestCookie> cookies) {
        for (ForestCookie cookie : cookies) {
            addCookie(cookie);
        }
    }

    /**
     * 批量添加Cookie头
     *
     * @param cookies {@link ForestCookie}对象列表
     * @param strict 是否严格匹配（只有匹配域名，以及没过期的 Cookie 才能添加）
     * @since 1.5.25
     */
    public void addCookies(List<ForestCookie> cookies, boolean strict) {
        for (ForestCookie cookie : cookies) {
            addCookie(cookie, strict);
        }
    }


    /**
     * 批量添加Cookie头
     *
     * @param cookies {@link ForestCookies}对象实例
     * @since 1.5.23
     */
    public void addCookies(ForestCookies cookies) {
        addCookies(cookies.allCookies(), cookies.strict());
    }

    /**
     * 设置请求头
     * 当前设置的请求头名称在本集合中已存在的情况下会覆盖原有同名请求头的值，否则便新增一个请求头
     * @param name 请求头名称
     * @param value 请求头的值
     */
    public void setHeader(String name, String value) {
        final ForestHeader header = getHeader(name);
        if (header != null) {
            if (header instanceof ForestCookieHeader) {
                headers.remove(header);
                cookieHeader = null;
                addHeader(name, value);
            } else if (header instanceof SimpleHeader) {
                ((SimpleHeader) header).setValue(value);
            } else {
                headers.remove(header);
                addHeader(name, value);
            }
        } else {
            addHeader(name, value);
        }
    }

    public void setHeader(String name, Lazy<?> lazyValue) {
        final ForestHeader header = getHeader(name);
        if (header != null) {
            if (header instanceof LazyHeader) {
                ((LazyHeader) header).setValue(lazyValue);
            } else {
                headers.remove(header);
                addHeader(name, lazyValue);
            }
        } else {
            addHeader(name, lazyValue);
        }

    }

    /**
     * 通过 Map 批量设置请求头
     *
     * @param map {@link Map}对象
     */
    public void setHeader(Map map) {
        if (map == null) {
            return;
        }
        for (Object key : map.keySet()) {
            final Object value = map.get(key);
            setHeader(String.valueOf(key), String.valueOf(value));
        }
    }


    /**
     * 获取本请求头集合的迭代器对象
     *
     * @return 本请求头集合的迭代器对象
     */
    public Iterator<ForestHeader> headerIterator() {
        return headers.iterator();
    }

    /**
     * 克隆Forest请求头Map
     *
     * @return 新的Forest请求头Map
     */
    public ForestHeaderMap clone(HasURL hasURL) {
        final ForestHeaderMap newHeaderMap = new ForestHeaderMap(hasURL);
        for (ForestHeader header : headers) {
            newHeaderMap.addHeader(header.clone(newHeaderMap));
        }
        for (ForestCookie cookie : requestCookies) {
            newHeaderMap.requestCookies.add(cookie);
        }
        return newHeaderMap;
    }

    /**
     * 在重定向目标 URL 确定后过滤当前 HeaderMap 中的 Cookie（含结构化 {@link ForestCookieHeader} 与非结构化 {@code Cookie} 头）
     */
    public void filterCookiesForRedirect(ForestURL originUrl, ForestURL targetUrl) {
        if (cookieHeader != null) {
            final boolean hasRemaining = cookieHeader.filterForRedirect(originUrl, targetUrl);
            if (!hasRemaining) {
                headers.remove(cookieHeader);
                cookieHeader = null;
            }
        }
        final String originHost = originUrl != null ? originUrl.getHost() : null;
        final String targetHost = targetUrl != null ? targetUrl.getHost() : null;
        final boolean sameHost = originHost != null && targetHost != null && originHost.equalsIgnoreCase(targetHost);
        if (!sameHost) {
            // 跨主机重定向时同步清除非结构化 SimpleHeader / LazyHeader 形式的 Cookie 头，避免凭据泄漏
            for (int i = headers.size() - 1; i >= 0; i--) {
                final ForestHeader header = headers.get(i);
                if (!(header instanceof ForestCookieHeader) && "Cookie".equalsIgnoreCase(header.getName())) {
                    headers.remove(i);
                }
            }
        }
    }
}
