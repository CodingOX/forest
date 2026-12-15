package com.dtflys.forest.http;

import com.dtflys.forest.Forest;
import com.dtflys.forest.utils.StringUtils;
import com.dtflys.forest.utils.URLEncoder;

import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;

/**
 * Forest 请求中的 Cookie 头
 *
 * @author gongjun[dt_flys@hotmail.com]
 * @since 1.5.23
 */
public class ForestCookieHeader extends SimpleHeader {

    private final Map<String, Map<String, ForestCookie>> cookies = new LinkedHashMap<>();


    public ForestCookieHeader(HasURL hasURL) {
        super(hasURL, "Cookie", null);
    }

    /**
     * 根据 Cookie 名称获取 Cookie 列表
     *
     * @param name Cookie 名称
     * @return {@link ForestCookie}对象实例
     */
    public List<ForestCookie> getCookies(String name) {
        final List<ForestCookie> results = new LinkedList<>();
        for (Map<String, ForestCookie> map : cookies.values()) {
            final ForestCookie  cookie = map.get(name.toLowerCase());
            if (cookie != null) {
                results.add(cookie);
            }
        }
        return results;
    }

    /**
     * 根据 path 获取 Cookie 哈希表
     *
     * @param path 路径
     * @return 哈希表, key: 字符串， value: {@link ForestCookie}对象实例
     */
    public Map<String, ForestCookie> getCookieMap(String path) {
        return cookies.get(path);
    }

    /**
     * 根据 Cookie 名称获取单个 Cookie
     *
     * @param name Cookie 名称
     * @return {@link ForestCookie}对象实例
     */
    public ForestCookie getCookie(String name) {
        for (Map.Entry<String, Map<String, ForestCookie>> entry : cookies.entrySet()) {
            final Map<String, ForestCookie> map = entry.getValue();
            final ForestCookie cookie = map.get(name.toLowerCase());
            if (cookie != null) {
                return cookie;
            }
        }
        return null;
    }

    /**
     * 根据 Path 和 Cookie 名称获取单个 Cookie
     *
     * @param path 路径
     * @param name Cookie 名称
     * @return {@link ForestCookie}对象实例
     */
    public ForestCookie getCookie(String path, String name) {
        final Map<String, ForestCookie> map = getCookieMap(path);
        if (map == null) {
            return null;
        }
        final ForestCookie  cookie = map.get(name.toLowerCase());
        if (cookie != null) {
            return cookie;
        }
        return null;
    }

    /**
     * 删除 Cookie
     *
     * @param cookie {@link ForestCookie}对象实例
     * @return {@link ForestCookie}对象实例
     */
    public ForestCookie removeCookie(ForestCookie cookie) {
        if (cookie == null || cookie.getName() == null) {
            return null;
        }
        final Map<String, ForestCookie> map = getCookieMap(cookie.getPath());
        if (map == null) {
            return null;
        }
        return map.remove(cookie.getName().toLowerCase());
    }

    /**
     * 添加Cookie头
     *
     * @param cookie {@link ForestCookie}对象实例
     * @return {@code true}: 添加Cookie成功，{@code false}: 添加Cookie失败
     * @since 1.5.23
     */
    public boolean addCookie(ForestCookie cookie) {
        return addCookie(cookie, true);
    }


    /**
     * 添加Cookie头
     *
     * @param cookie {@link ForestCookie}对象实例
     * @param strict 是否严格匹配（只有匹配域名，以及没过期的 Cookie 才能添加）
     * @return {@code true}: 添加Cookie成功，{@code false}: 添加Cookie失败
     * @since 1.5.25
     */
    public boolean addCookie(ForestCookie cookie, boolean strict) {
        if (cookie == null) {
            return false;
        }
        final ForestURL url = hasURL.url();
        if (strict && !cookie.matchURL(url)) {
            return false;
        }
        if (strict && cookie.isPersistent() && cookie.isExpired(new Date())) {
            return false;
        }
        final String name = cookie.getName();
        if (StringUtils.isBlank(name)) {
            return false;
        }
        final String path = cookie.getPath();
        final Map<String, ForestCookie> map = cookies.computeIfAbsent(path, key -> new LinkedHashMap<>());
        map.put(name.toLowerCase(), cookie);
        return true;
    }


    /**
     * 批量添加Cookie头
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
     * 获取所有 Cookie 列表
     *
     * @return {@link ForestCookie}对象列表
     */
    public List<ForestCookie> getCookies() {
        final List<ForestCookie> results = new LinkedList<>();
        for (Map<String, ForestCookie> map : cookies.values()) {
            for (ForestCookie cookie : map.values()) {
                results.add(cookie);
            }
        }
        return results;
    }


    @Override
    public String getValue() {
        final List<ForestCookie> list = getCookies();
        final int len = list.size();
        if (len == 0) {
            return "";
        }
        final StringBuilder builder = new StringBuilder();
        for (int i = 0; i < len; i++) {
            final ForestCookie cookie = list.get(i);
            builder.append(cookie.getName())
                    .append("=")
                    .append(cookie.getValue());
            if (i < len - 1) {
                builder.append("; ");
            }
        }
        return builder.toString();
    }

    /**
     * 深克隆 Cookie 头及其内部所有 {@link ForestCookie}，避免回退为 {@code SimpleHeader("Cookie", null)}
     */
    @Override
    public ForestCookieHeader clone(ForestHeaderMap headerMap) {
        final ForestCookieHeader cloned = new ForestCookieHeader(headerMap.hasURL);
        for (ForestCookie cookie : getCookies()) {
            if (cookie != null) {
                cloned.addCookie(cookie.clone(), false);
            }
        }
        return cloned;
    }

    /**
     * 按重定向目标 URL 过滤当前 Cookie 集合：
     * <ul>
     *     <li>已过期的持久化 Cookie 丢弃；</li>
     *     <li>无显式 {@code domain} 的手加 Cookie 仅在同主机名时保留（按 RFC 6265 允许同主机不同端口），同时校验协议降级与路径；</li>
     *     <li>有显式 {@code domain} 的 Cookie 须满足 {@link ForestCookie#matchURL(ForestURL)}（含 {@code hostOnly}、{@code Secure} 与 {@code Path}）。</li>
     * </ul>
     *
     * @param originUrl 重定向前源请求 URL
     * @param targetUrl 重定向后目标请求 URL
     * @return {@code true}: 过滤后仍有保留的 Cookie；{@code false}: 已全部过滤为空
     */
    public boolean filterForRedirect(ForestURL originUrl, ForestURL targetUrl) {
        final Date now = new Date();
        final String originHost = originUrl != null ? originUrl.getHost() : null;
        final String targetHost = targetUrl != null ? targetUrl.getHost() : null;
        final boolean sameHost = originHost != null && targetHost != null && originHost.equalsIgnoreCase(targetHost);
        final java.util.Iterator<Map.Entry<String, Map<String, ForestCookie>>> pathIt = cookies.entrySet().iterator();
        while (pathIt.hasNext()) {
            final Map<String, ForestCookie> map = pathIt.next().getValue();
            final java.util.Iterator<Map.Entry<String, ForestCookie>> cookieIt = map.entrySet().iterator();
            while (cookieIt.hasNext()) {
                final ForestCookie cookie = cookieIt.next().getValue();
                boolean keep = cookie != null;
                if (keep && cookie.isPersistent() && cookie.isExpired(now)) {
                    keep = false;
                }
                if (keep && targetUrl != null) {
                    if (cookie.getDomain() == null) {
                        keep = sameHost && cookie.matchURL(targetUrl);
                    } else {
                        keep = cookie.matchURL(targetUrl);
                    }
                }
                if (!keep) {
                    cookieIt.remove();
                }
            }
            if (map.isEmpty()) {
                pathIt.remove();
            }
        }
        return !cookies.isEmpty();
    }

}
