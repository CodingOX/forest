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
        // 本实例显式设置的端口（含 setAddress(..., true) 显式重置为 -1）不得回退到模板旧端口
        if (port != null) {
            final Integer portInt = ForestVariable.getIntegerValue(port, request);
            return URLUtils.isNotNonePort(portInt) ? portInt : -1;
        }
        final ForestURL url = checkAndRefreshURL();
        if (url != null) {
            final Integer renderedPort = ForestVariable.getIntegerValue(url.port, request);
            if (URLUtils.isNotNonePort(renderedPort)) {
                return renderedPort;
            }
        }
        return null;
    }

    @Override
    public String getScheme() {
        final String ownScheme = ForestVariable.getStringValue(this.scheme, request);
        if (StringUtils.isNotEmpty(ownScheme)) {
            return normalizeScheme(ownScheme);
        }
        // 与 getHost()/getUserInfo() 保持一致：未强制覆盖 host 时，方法级 address 优先于模板渲染出的 scheme
        if (address != null && StringUtils.isEmpty(ForestVariable.getStringValue(this.host, request))) {
            final String addressScheme = address.getScheme();
            if (StringUtils.isNotEmpty(addressScheme)) {
                return normalizeScheme(addressScheme);
            }
        }
        final ForestURL url = checkAndRefreshURL();
        if (url != null) {
            final String renderedScheme = ForestVariable.getStringValue(url.scheme, request);
            if (StringUtils.isNotEmpty(renderedScheme)) {
                return normalizeScheme(renderedScheme);
            }
        }
        if (address != null) {
            final String addressScheme = address.getScheme();
            if (StringUtils.isNotEmpty(addressScheme)) {
                return normalizeScheme(addressScheme);
            }
        }
        if (baseURL != null) {
            final String baseScheme = baseURL.getScheme();
            if (StringUtils.isNotEmpty(baseScheme)) {
                return normalizeScheme(baseScheme);
            }
        }
        if (baseAddress != null) {
            final String baseAddressScheme = baseAddress.getScheme();
            if (StringUtils.isNotEmpty(baseAddressScheme)) {
                return normalizeScheme(baseAddressScheme);
            }
        }
        if (mergedURL != null) {
            final String mergedScheme = mergedURL.getScheme();
            if (StringUtils.isNotEmpty(mergedScheme)) {
                return normalizeScheme(mergedScheme);
            }
        }
        return normalizeScheme(null);
    }

    @Override
    public int getPort() {
        // 1) 显式设置在本实例的端口（含 setAddress(..., true) 显式重置为 -1）优先级最高
        if (this.port != null) {
            final Integer ownPort = ForestVariable.getIntegerValue(this.port, request);
            if (URLUtils.isNotNonePort(ownPort)) {
                return normalizePort(ownPort, isSSL());
            }
            if (ownPort != null && ownPort == -1) {
                return normalizePort(-1, isSSL());
            }
        }
        final String ownScheme = ForestVariable.getStringValue(this.scheme, request);
        final String ownHost = ForestVariable.getStringValue(this.host, request);
        if (StringUtils.isNotEmpty(ownScheme) && StringUtils.isNotEmpty(ownHost)) {
            return normalizePort(-1, isSSL());
        }
        // 2) 方法级 @Address（非强制 setAddress(addr, false)）与 getHost()/getUserInfo()/getScheme() 对齐，优先于模板 URL
        if (address != null && StringUtils.isEmpty(ownHost)) {
            final int addressPort = address.getPort();
            if (URLUtils.isNotNonePort(addressPort)) {
                return normalizePort(addressPort, isSSL());
            }
            if (StringUtils.isNotEmpty(address.getHost()) || StringUtils.isNotEmpty(address.getScheme())) {
                return normalizePort(-1, isSSL());
            }
        }
        // 3) 模板渲染出的动态 URL（守护 #11：完整动态 URL 省略端口时不继承接口 baseAddress 端口）
        final ForestURL url = checkAndRefreshURL();
        if (url != null) {
            final Integer renderedPort = ForestVariable.getIntegerValue(url.port, request);
            if (URLUtils.isNotNonePort(renderedPort)) {
                return normalizePort(renderedPort, isSSL());
            }
            final String renderedScheme = ForestVariable.getStringValue(url.scheme, request);
            final String renderedHost = ForestVariable.getStringValue(url.host, request);
            if (StringUtils.isNotEmpty(renderedScheme) && StringUtils.isNotEmpty(renderedHost)) {
                return normalizePort(-1, isSSL());
            }
        }
        // 4) 兜底回退链路：address -> baseURL -> baseAddress -> mergedURL
        if (address != null) {
            final int addressPort = address.getPort();
            if (URLUtils.isNotNonePort(addressPort)) {
                return normalizePort(addressPort, isSSL());
            }
        }
        if (baseURL != null) {
            final int basePort = baseURL.getPort();
            if (URLUtils.isNotNonePort(basePort)) {
                return basePort;
            }
        }
        if (baseAddress != null) {
            final int baseAddressPort = baseAddress.getPort();
            if (URLUtils.isNotNonePort(baseAddressPort)) {
                return normalizePort(baseAddressPort, isSSL());
            }
        }
        if (mergedURL != null) {
            final int mergedPort = mergedURL.getPort();
            if (URLUtils.isNotNonePort(mergedPort)) {
                return normalizePort(mergedPort, isSSL());
            }
        }
        return normalizePort(-1, isSSL());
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
