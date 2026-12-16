package com.dtflys.forest.http.cookie;

import com.dtflys.forest.http.ForestCookies;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestURL;

/**
 * Forest Cookie 储存接口
 * 
 * @since 1.7.0
 */
public interface ForestCookieStorage {

    /**
     * 通过 URL 加载 Cookie，并将符合条件到的 Cookie 加载到传入 Cookie 集合中
     * 
     * @param url 请求 URL
     * @param cookies Cookie 集合
     * @since 1.7.0
     */
    default void load(ForestURL url, ForestCookies cookies) {
        if (cookies == null) {
            return;
        }
        final ForestCookies loadedCookies = load(url);
        if (loadedCookies != null) {
            // 保留旧单参返回集合的 strict=false 配置（即使集合为空）
            if (!loadedCookies.strict()) {
                cookies.strict(false);
            }
            if (loadedCookies.size() > 0) {
                cookies.addAllCookies(loadedCookies.allCookies());
            }
        }
    }

    /**
     * 通过请求上下文与 URL 加载 Cookie，并将符合条件的 Cookie 填充到传入集合中
     *
     * @param request 请求对象（可为 {@code null}）
     * @param url     请求 URL
     * @param cookies 目标 Cookie 集合
     * @since 1.9.0
     */
    default void load(ForestRequest request, ForestURL url, ForestCookies cookies) {
        if (cookies == null) {
            return;
        }
        // 无反射委派链：新 3 参 -> 新 request 版 2 参 -> 旧 2 参 -> 旧单参
        final ForestCookies loadedCookies = load(request, url);
        if (loadedCookies != null) {
            // 保留内层集合设置的 strict=false 状态，兼容仅覆写旧 load(ForestURL, ForestCookies) 的实现
            if (!loadedCookies.strict()) {
                cookies.strict(false);
            }
            if (loadedCookies.size() > 0) {
                cookies.addAllCookies(loadedCookies.allCookies());
            }
        }
    }

    /**
     * 通过请求上下文与 URL 获取可加载的 Cookie 集合
     *
     * @param request 请求对象（可为 {@code null}）
     * @param url     请求 URL
     * @return Forest Cookie 集合
     * @since 1.9.0
     */
    default ForestCookies load(ForestRequest request, ForestURL url) {
        final ForestCookies cookies = new ForestCookies();
        load(url, cookies);
        return cookies;
    }

    /**
     * 通过 URL 获取可加载的 Cookie 集合
     * 
     * @param url 请求 URL
     * @return Forest Cookie 集合
     * @since 1.7.0
     */
    ForestCookies load(ForestURL url);

    /**
     * 基于请求上下文保存 Cookie（默认委派 {@link #save(ForestCookies)} 以保证向后兼容）
     *
     * @param request 请求对象（可为 {@code null}）
     * @param cookies Forest Cookie 集合
     * @since 1.9.0
     */
    default void save(ForestRequest request, ForestCookies cookies) {
        save(cookies);
    }

    /**
     * 保存 Cookie
     * 
     * @param cookies Forest Cookie 集合
     * @since 1.7.0
     */
    void save(ForestCookies cookies);

    /**
     * 清空 Cookie
     *
     * @since 1.7.4
     */
    void clear();

}
