package com.dtflys.forest.http;


import com.dtflys.forest.mapping.MappingListener;
import com.dtflys.forest.mapping.MappingTemplate;
import com.dtflys.forest.mapping.MappingURLTemplate;
import com.dtflys.forest.reflection.ForestVariable;
import com.dtflys.forest.utils.StringUtils;
import com.dtflys.forest.utils.URLUtils;

import java.util.concurrent.locks.ReentrantLock;

public class ForestDynamicURL extends ForestURL implements MappingListener {

    private final MappingURLTemplate template;

    private final ReentrantLock renderLock = new ReentrantLock();

    private volatile ForestURL renderedURL;
    
    

    public ForestDynamicURL(MappingURLTemplate template) {
        this.template = template;
    }

    private ForestDynamicURL(MappingURLTemplate template, ForestURL lastURL) {
        this.template = template;
        this.mergedURL = lastURL;
    }


    private ForestURL checkAndRefreshURL() {
        ForestURL current = this.renderedURL;
        if (current == null && request != null) {
            renderLock.lock();
            try {
                current = this.renderedURL;
                if (current == null && request != null) {
                    // 先在局部对象完成渲染再发布给 volatile 字段，避免多线程并发读取到半初始化对象导致 host 丢失
                    final ForestURL localUrl = new ForestURL();
                    query.clear();
                    template.render(localUrl, request, request.arguments(), query);
                    this.renderedURL = localUrl;
                    current = localUrl;
                }
            } finally {
                renderLock.unlock();
            }
        }
        return current;
    }

    @Override
    public ForestQueryMap getQuery() {
        checkAndRefreshURL();
        return query;
    }

    @Override
    protected String getHostWithoutBaseURL() {
        final String hostStr = ForestVariable.getStringValue(host, request);
        if (StringUtils.isNotEmpty(hostStr)) {
            return hostStr;
        }
        final ForestURL url = checkAndRefreshURL();
        return ForestVariable.getStringValue(url.host, request);
    }

    @Override
    public String getUserInfo() {
        if (StringUtils.isNotEmpty(userInfo)) {
            return userInfo;
        }
        // 与 getHost() 保持相同优先级：方法级 address 优先于模板渲染出的 URL；
        // 当 address 覆盖了 host 且自身未配置 userInfo 时，不再回退读取模板旧主机的凭据，防止跨主机凭据泄露
        if (address != null) {
            final String addressUserInfo = address.getUserInfo();
            if (StringUtils.isNotEmpty(addressUserInfo)) {
                return addressUserInfo;
            }
            if (StringUtils.isEmpty(ForestVariable.getStringValue(host, request))
                    && StringUtils.isNotEmpty(address.getHost())) {
                return null;
            }
        }
        final ForestURL url = checkAndRefreshURL();
        final String renderedUserInfo = url.getUserInfo();
        if (StringUtils.isNotEmpty(renderedUserInfo)) {
            return renderedUserInfo;
        }
        if (baseURL != null) {
            final String baseUserInfo = baseURL.getUserInfo();
            if (StringUtils.isNotEmpty(baseUserInfo)) {
                return baseUserInfo;
            }
        }
        if (baseAddress != null && !isBaseAddressOverridden()) {
            final String baseAddressUserInfo = baseAddress.getUserInfo();
            if (StringUtils.isNotEmpty(baseAddressUserInfo)) {
                return baseAddressUserInfo;
            }
        }
        if (mergedURL != null) {
            final String mergedUserInfo = mergedURL.getUserInfo();
            if (StringUtils.isNotEmpty(mergedUserInfo)) {
                return mergedUserInfo;
            }
        }
        return renderedUserInfo;
    }

    @Override
    public String getHost() {
        final String hostStr = getHost(ForestVariable.getStringValue(host, request));
        if (StringUtils.isNotEmpty(hostStr)) {
            return hostStr;
        }
        final ForestURL url = checkAndRefreshURL();
        final String renderedHost = normalizeHost(ForestVariable.getStringValue(url.host, request));
        if (StringUtils.isNotEmpty(renderedHost)) {
            return renderedHost;
        }
        if (address != null) {
            final String addressHost = normalizeHost(address.getHost());
            if (StringUtils.isNotEmpty(addressHost)) {
                return addressHost;
            }
        }
        if (baseURL != null) {
            final String baseHost = normalizeHost(baseURL.getHost());
            if (StringUtils.isNotEmpty(baseHost)) {
                return baseHost;
            }
        }
        if (baseAddress != null) {
            final String baseAddressHost = normalizeHost(baseAddress.getHost());
            if (StringUtils.isNotEmpty(baseAddressHost)) {
                return baseAddressHost;
            }
        }
        if (mergedURL != null) {
            final String mergedHost = normalizeHost(mergedURL.getHost());
            if (StringUtils.isNotEmpty(mergedHost)) {
                return mergedHost;
            }
        }
        return renderedHost;
    }

    @Override
    protected Integer getPortWithoutBaseURL() {
        final Integer portInt = ForestVariable.getIntegerValue(port, request);
        if (URLUtils.isNotNonePort(portInt)) {
            return portInt;
        }
        final ForestURL url = checkAndRefreshURL();
        final Integer renderedPort = ForestVariable.getIntegerValue(url.port, request);
        if (URLUtils.isNotNonePort(renderedPort)) {
            return renderedPort;
        }
        return null;
    }


    @Override
    public String getPath() {
        final String pathStr = ForestVariable.getStringValue(path, request);
        if (StringUtils.isNotEmpty(pathStr)) {
            return pathStr;
        }
        final ForestURL url = checkAndRefreshURL();
        return url.getPath();
    }

    @Override
    protected String getBasePath() {
        if (StringUtils.isNotEmpty(basePath)) {
            return basePath;
        }
        final ForestURL url = checkAndRefreshURL();
        final String renderedBasePath = url.getBasePath();
        if (StringUtils.isNotEmpty(renderedBasePath)) {
            return renderedBasePath;
        }
        if (address != null) {
            final String addressBasePath = address.getBasePath();
            if (StringUtils.isNotEmpty(addressBasePath)) {
                return addressBasePath;
            }
        }
        if (baseAddress != null && !isBaseAddressOverridden()) {
            final String baseAddressBasePath = baseAddress.getBasePath();
            if (StringUtils.isNotEmpty(baseAddressBasePath)) {
                return baseAddressBasePath;
            }
        }
        if (mergedURL != null) {
            final String mergedBasePath = mergedURL.getBasePath();
            if (StringUtils.isNotEmpty(mergedBasePath)) {
                return mergedBasePath;
            }
        }
        return renderedBasePath;
    }

    @Override
    protected String getSchemeWithoutBaseURL() {
        final String schemeStr = ForestVariable.getStringValue(scheme, request);
        if (StringUtils.isNotEmpty(schemeStr)) {
            return normalizeScheme(schemeStr);
        }
        final ForestURL url = checkAndRefreshURL();
        final String renderedScheme = ForestVariable.getStringValue(url.scheme, request);
        if (StringUtils.isNotEmpty(renderedScheme)) {
            return normalizeScheme(renderedScheme);
        }
        return null;
    }


    @Override
    public String getRef() {
        String refStr = ForestVariable.getStringValue(ref, request);
        if (StringUtils.isNotEmpty(refStr)) {
            return refStr;
        }
        final ForestURL url = checkAndRefreshURL();
        final String renderedRef = url.getRef();
        if (StringUtils.isNotEmpty(renderedRef)) {
            return renderedRef;
        }
        if (baseURL != null) {
            final String baseRef = baseURL.getRef();
            if (StringUtils.isNotEmpty(baseRef)) {
                return baseRef;
            }
        }
        return refStr;
    }

    @Override
    public ForestURL mergeURLWith(ForestURL url) {
        final ForestDynamicURL newURL = new ForestDynamicURL(template, url);
        newURL.query = this.query;
        return newURL;
    }

    @Override
    public void clear() {
        super.clear();
        this.renderedURL = null;
    }

    @Override
    public void onChanged(MappingTemplate template, Object newValue) {

    }

    @Override
    public ForestDynamicURL clone(ForestRequest newRequest) {
        ForestDynamicURL clone = new ForestDynamicURL(template);
        clone.request = newRequest;
        clone.mergedURL = mergedURL == null ? null : mergedURL.clone(newRequest);
        clone.baseURL = baseURL == null ? null : baseURL.clone(newRequest);
        clone.address = address;
        clone.baseAddress = baseAddress;
        clone.query = query == null ? null : query.clone(newRequest);
        clone.scheme = scheme;
        clone.host = host;
        clone.port = port;
        clone.userInfo = userInfo;
        clone.basePath = basePath;
        clone.path = path;
        clone.ref = ref;
        clone.ssl = ssl;
        clone.clear();
        return clone;

    }
}
