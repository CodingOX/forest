package com.dtflys.forest.lifecycles.base;

import com.dtflys.forest.annotation.BaseRequest;
import com.dtflys.forest.interceptor.Interceptor;
import com.dtflys.forest.lifecycles.BaseAnnotationLifeCycle;
import com.dtflys.forest.proxy.InterfaceProxyHandler;
import com.dtflys.forest.reflection.MetaRequest;
import com.dtflys.forest.utils.StringUtils;

/**
 * @author gongjun[dt_flys@hotmail.com]
 * @since 2020-08-23 23:03
 */
public class BaseRequestLifeCycle implements BaseAnnotationLifeCycle<BaseRequest> {

    @Override
    public void onProxyHandlerInitialized(InterfaceProxyHandler interfaceProxyHandler, BaseRequest annotation) {
        final MetaRequest baseMetaRequest = interfaceProxyHandler.getBaseMetaRequest();
        final String baseURLValue = annotation.baseURL();
        if (StringUtils.isNotBlank(baseURLValue)) {
            final String baseURL = baseURLValue.trim();
            baseMetaRequest.setUrl(baseURL);
        }

        final String baseContentType = annotation.contentType();
        final String baseContentEncoding = annotation.contentEncoding();
        final String baseUserAgent = annotation.userAgent();
        final String baseCharset = annotation.charset();
        final String baseSslProtocol = annotation.sslProtocol();
        final String baseKeyStore = annotation.keyStore();

        // 仅在属性非空/非默认时增量写入 baseMetaRequest，避免多 @BaseRequest 叠加时后置默认空值抹掉先置配置
        if (StringUtils.isNotBlank(baseContentType)) {
            baseMetaRequest.setContentType(baseContentType);
        }
        if (StringUtils.isNotBlank(baseContentEncoding)) {
            baseMetaRequest.setContentEncoding(baseContentEncoding);
        }
        if (StringUtils.isNotBlank(baseUserAgent)) {
            baseMetaRequest.setUserAgent(baseUserAgent);
        }
        if (StringUtils.isNotBlank(baseCharset)) {
            baseMetaRequest.setCharset(baseCharset);
        }
        if (StringUtils.isNotBlank(baseSslProtocol)) {
            baseMetaRequest.setSslProtocol(baseSslProtocol);
        }
        if (StringUtils.isNotBlank(baseKeyStore)) {
            baseMetaRequest.setKeyStore(baseKeyStore);
        }

        final String[] headerArray = annotation.headers();
        final Integer baseTimeout = annotation.timeout() == -1 ? null : annotation.timeout();
        final Integer baseConnectTimeout = annotation.connectTimeout() == -1 ? null : annotation.connectTimeout();
        final Integer baseReadTimeout = annotation.readTimeout() == -1 ? null : annotation.readTimeout();

        final Class<?> baseRetryerClass = annotation.retryer();
        final Integer baseRetryCount = annotation.retryCount() == -1 ? null : annotation.retryCount();
        final Long baseMaxRetryInterval = annotation.maxRetryInterval();

        if (headerArray != null && headerArray.length > 0) {
            baseMetaRequest.setHeaders(headerArray);
        }

        if (baseTimeout != null && baseTimeout >= 0) {
            baseMetaRequest.setTimeout(baseTimeout);
        }

        if (baseConnectTimeout != null && baseConnectTimeout >= 0) {
            baseMetaRequest.setConnectTimeout(baseConnectTimeout);
        }

        if (baseReadTimeout != null && baseReadTimeout >= 0) {
            baseMetaRequest.setReadTimeout(baseReadTimeout);
        }

        if (baseRetryerClass != null && !Object.class.equals(baseRetryerClass)) {
            baseMetaRequest.setRetryer(baseRetryerClass);
        }
        if (baseRetryCount != null && baseRetryCount >= 0) {
            baseMetaRequest.setRetryCount(baseRetryCount);
        }
        if (baseMaxRetryInterval != null && baseMaxRetryInterval >= 0) {
            baseMetaRequest.setMaxRetryInterval(baseMaxRetryInterval);
        }

        final Class<? extends Interceptor>[] baseInterceptorClasses = annotation.interceptor();
        if (baseInterceptorClasses != null && baseInterceptorClasses.length > 0) {
            baseMetaRequest.setInterceptor(baseInterceptorClasses);
        }

    }
}
