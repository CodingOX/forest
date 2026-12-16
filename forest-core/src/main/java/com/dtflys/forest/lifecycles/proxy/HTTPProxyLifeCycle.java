package com.dtflys.forest.lifecycles.proxy;

import com.dtflys.forest.annotation.HTTPProxy;
import com.dtflys.forest.callback.HTTPProxySource;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestHeaderMap;
import com.dtflys.forest.http.ForestProxy;
import com.dtflys.forest.http.ForestProxyType;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.lifecycles.MethodAnnotationLifeCycle;
import com.dtflys.forest.mapping.MappingTemplate;
import com.dtflys.forest.reflection.ForestMethod;
import com.dtflys.forest.utils.StringUtils;

/**
 * HTTP正向代理生命周期类
 *
 * @author gongjun[dt_flys@hotmail.com]
 * @since 1.5.0-BETA5
 */
public class HTTPProxyLifeCycle implements MethodAnnotationLifeCycle<HTTPProxy, Void> {

    public static final String PARAM_KEY_EFFECTIVE_PROXY = "__http_proxy_effective_spec";
    private static final String ATTR_KEY_APPLIED = "__http_proxy_applied";

    /**
     * 预编译的正向代理配置快照（支持类级与方法级叠加合并，并在请求期按需单次求值）
     */
    private static final class ProxySpec {
        private final ForestProxyType type;
        private final MappingTemplate hostTemplate;
        private final MappingTemplate portTemplate;
        private final MappingTemplate usernameTemplate;
        private final MappingTemplate passwordTemplate;
        private final MappingTemplate[] headersTemplates;
        private final MappingTemplate enabledTemplate;
        private final Class<? extends HTTPProxySource> proxySourceClass;

        private ProxySpec(
                ForestProxyType type,
                MappingTemplate hostTemplate,
                MappingTemplate portTemplate,
                MappingTemplate usernameTemplate,
                MappingTemplate passwordTemplate,
                MappingTemplate[] headersTemplates,
                MappingTemplate enabledTemplate,
                Class<? extends HTTPProxySource> proxySourceClass) {
            this.type = type;
            this.hostTemplate = hostTemplate;
            this.portTemplate = portTemplate;
            this.usernameTemplate = usernameTemplate;
            this.passwordTemplate = passwordTemplate;
            this.headersTemplates = headersTemplates;
            this.enabledTemplate = enabledTemplate;
            this.proxySourceClass = proxySourceClass;
        }
    }

    @Override
    public void onInvokeMethod(ForestRequest request, ForestMethod method, Object[] args) {
        // 类级与方法级同时标注 @HTTPProxy 时链上存在两个生命周期实例，单次请求只允许执行一次
        if (Boolean.TRUE.equals(getAttribute(request, ATTR_KEY_APPLIED))) {
            return;
        }
        addAttribute(request, ATTR_KEY_APPLIED, Boolean.TRUE);

        final ProxySpec spec = (ProxySpec) method.getExtensionParameterValue(PARAM_KEY_EFFECTIVE_PROXY);
        if (spec != null) {
            applyFromSpec(request, args, spec);
            return;
        }

        // 兜底路径：手动通过 request.addInterceptorAttributes 注入且未经 onMethodInitialized 编译的场景
        applyFromFallbackAttributes(request, method, args);
    }

    private void applyFromSpec(ForestRequest request, Object[] args, ProxySpec spec) {
        final String enabledStr = spec.enabledTemplate != null ? spec.enabledTemplate.render(request, args) : "true";
        if (!parseAndValidateEnabled(enabledStr)) {
            request.setProxy(null);
            return;
        }

        final String host = spec.hostTemplate != null ? spec.hostTemplate.render(request, args) : null;
        if (StringUtils.isBlank(host)) {
            if (spec.proxySourceClass != null && !spec.proxySourceClass.isInterface()) {
                final HTTPProxySource proxySource = request.getConfiguration().getForestObject(spec.proxySourceClass);
                if (proxySource != null) {
                    request.setProxy(proxySource.getProxy(request));
                    return;
                }
            }
            throw new ForestRuntimeException("[Forest] Proxy host cannot be empty!");
        }

        final String portStr = spec.portTemplate != null ? spec.portTemplate.render(request, args) : null;
        final String username = spec.usernameTemplate != null ? spec.usernameTemplate.render(request, args) : null;
        final String password = spec.passwordTemplate != null ? spec.passwordTemplate.render(request, args) : null;
        final int port = parsePort(portStr);

        final ForestProxy proxy = new ForestProxy(spec.type, host, port);
        if (StringUtils.isNotEmpty(username)) {
            proxy.setUsername(username);
        }
        if (StringUtils.isNotEmpty(password)) {
            proxy.setPassword(password);
        }
        addRenderedHeaders(proxy, spec.headersTemplates, request, args);
        request.setProxy(proxy);
    }

    private void applyFromFallbackAttributes(ForestRequest request, ForestMethod method, Object[] args) {
        final Object enabledAttr = getAttribute(request, "enabled");
        final String enabledStr = enabledAttr == null ? "true" : String.valueOf(enabledAttr);
        if (!parseAndValidateEnabled(enabledStr)) {
            request.setProxy(null);
            return;
        }
        final ForestProxyType typeAttr = (ForestProxyType) getAttribute(request, "type");
        final ForestProxyType type = typeAttr != null ? typeAttr : ForestProxyType.HTTP;
        final String host = getAttributeAsString(request, "host");
        if (StringUtils.isBlank(host)) {
            final Class<?> sourceClass = getAttribute(request, "source", Class.class);
            if (sourceClass != null && HTTPProxySource.class.isAssignableFrom(sourceClass) && !sourceClass.isInterface()) {
                final HTTPProxySource proxySource = (HTTPProxySource) request.getConfiguration().getForestObject(sourceClass);
                if (proxySource != null) {
                    request.setProxy(proxySource.getProxy(request));
                    return;
                }
            }
            throw new ForestRuntimeException("[Forest] Proxy host cannot be empty!");
        }
        final int port = parsePort(getAttributeAsString(request, "port"));
        final ForestProxy proxy = new ForestProxy(type, host, port);
        final String username = getAttributeAsString(request, "username");
        final String password = getAttributeAsString(request, "password");
        if (StringUtils.isNotEmpty(username)) {
            proxy.setUsername(username);
        }
        if (StringUtils.isNotEmpty(password)) {
            proxy.setPassword(password);
        }
        final String[] headers = (String[]) getAttribute(request, "headers");
        if (headers != null && headers.length > 0) {
            final ForestHeaderMap headerMap = proxy.getHeaders();
            for (String headerText : headers) {
                addHeaderText(headerMap, headerText);
            }
        }
        request.setProxy(proxy);
    }

    /**
     * 严格布尔校验：去除首尾空白并忽略大小写，仅 {@code "true"} 启用、{@code "false"} 禁用，其余值直接抛异常快速失败
     */
    private static boolean parseAndValidateEnabled(final String enabledStr) {
        if (enabledStr == null) {
            throw new ForestRuntimeException("[Forest] Invalid @HTTPProxy 'enabled' value: null, expected 'true' or 'false'");
        }
        final String trimmed = enabledStr.trim();
        if ("true".equalsIgnoreCase(trimmed)) {
            return true;
        }
        if ("false".equalsIgnoreCase(trimmed)) {
            return false;
        }
        throw new ForestRuntimeException(
                "[Forest] Invalid @HTTPProxy 'enabled' value: '" + enabledStr + "', expected 'true' or 'false'");
    }

    private static int parsePort(final String portStr) {
        int port = 80;
        if (StringUtils.isNotBlank(portStr)) {
            try {
                port = Integer.parseInt(portStr.trim());
            } catch (Throwable ignored) {
            }
        }
        return port;
    }

    private static void addRenderedHeaders(
            final ForestProxy proxy,
            final MappingTemplate[] headersTemplates,
            final ForestRequest request,
            final Object[] args) {
        if (headersTemplates == null || headersTemplates.length == 0) {
            return;
        }
        final ForestHeaderMap headerMap = proxy.getHeaders();
        for (MappingTemplate template : headersTemplates) {
            if (template == null) {
                continue;
            }
            addHeaderText(headerMap, template.render(request, args));
        }
    }

    private static void addHeaderText(final ForestHeaderMap headerMap, final String headerText) {
        if (headerText == null) {
            return;
        }
        final String[] headerNameValue = headerText.split(":", 2);
        if (headerNameValue.length > 1) {
            final String name = headerNameValue[0].trim();
            final String value = headerNameValue[1].trim();
            if (headerMap.getHeader(name) == null) {
                headerMap.addHeader(name, value);
            }
        }
    }

    @Override
    public boolean beforeExecute(ForestRequest request) {
        return true;
    }

    @Override
    public void onMethodInitialized(ForestMethod method, HTTPProxy annotation) {
        final ProxySpec existing = (ProxySpec) method.getExtensionParameterValue(PARAM_KEY_EFFECTIVE_PROXY);
        final MappingTemplate enabledTemplate = method.makeTemplate(HTTPProxy.class, "enabled", annotation.enabled());

        // 若接口级已声明 @HTTPProxy，而方法级仅配置开关（未显式声明 host 与非接口 source），则继承接口级代理详情仅覆写 enabled
        if (existing != null
                && StringUtils.isBlank(annotation.host())
                && (annotation.source() == null || annotation.source().isInterface())) {
            method.setExtensionParameterValue(PARAM_KEY_EFFECTIVE_PROXY, new ProxySpec(
                    existing.type,
                    existing.hostTemplate,
                    existing.portTemplate,
                    existing.usernameTemplate,
                    existing.passwordTemplate,
                    existing.headersTemplates,
                    enabledTemplate,
                    existing.proxySourceClass));
            return;
        }

        final String[] headersStr = annotation.headers();
        final MappingTemplate[] headersTemplates = new MappingTemplate[headersStr.length];
        for (int i = 0; i < headersStr.length; i++) {
            headersTemplates[i] = method.makeTemplate(HTTPProxy.class, "headers", headersStr[i]);
        }
        final Class<? extends HTTPProxySource> sourceClass = annotation.source();
        method.setExtensionParameterValue(PARAM_KEY_EFFECTIVE_PROXY, new ProxySpec(
                annotation.type(),
                method.makeTemplate(HTTPProxy.class, "host", annotation.host()),
                method.makeTemplate(HTTPProxy.class, "port", annotation.port()),
                method.makeTemplate(HTTPProxy.class, "username", annotation.username()),
                method.makeTemplate(HTTPProxy.class, "password", annotation.password()),
                headersTemplates,
                enabledTemplate,
                (sourceClass != null && !sourceClass.isInterface()) ? sourceClass : null));
    }
}
