package com.dtflys.forest.mapping;

import com.dtflys.forest.Forest;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.config.ForestProperties;
import com.dtflys.forest.config.VariableScope;
import com.dtflys.forest.converter.json.ForestJsonConverter;
import com.dtflys.forest.exceptions.*;
import com.dtflys.forest.http.*;
import com.dtflys.forest.reflection.ForestMethod;
import com.dtflys.forest.utils.ForestCache;
import com.dtflys.forest.utils.StringUtils;
import com.dtflys.forest.utils.URLUtils;

import java.lang.annotation.Annotation;
import java.lang.reflect.Array;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static com.dtflys.forest.Forest.constant;

public class MappingURLTemplate extends MappingTemplate {

    private final static ForestCache<String, MappingURLTemplate> URL_TEMPLATE_CACHE = new ForestCache<>(256);

    private final static int MAX_CACHE_SIZE = 128;

    public static MappingURLTemplate get(final String text) {
        return get(Forest.config(), text);
    }

    public static MappingURLTemplate get(
            final ForestConfiguration configuration,
            final String text) {
        return get(null, configuration, null, text);
    }

    public static MappingURLTemplate get(
            final Class<? extends Annotation> annotationType,
            final ForestConfiguration configuration,
            final String attributeName,
            final String text) {
        return get(annotationType, null, configuration, attributeName, text);
    }

    public static MappingURLTemplate get(
            final Class<? extends Annotation> annotationType,
            final ForestMethod method,
            final ForestConfiguration configuration,
            final String attributeName,
            final String text) {
        if (StringUtils.isEmpty(text)) {
            throw new IllegalArgumentException("url text cannot be empty");
        }
        if (text.length() <= MAX_CACHE_SIZE) {
            final MappingURLTemplate cached = URL_TEMPLATE_CACHE.get(text, () ->
                    create(annotationType, method, configuration, attributeName, text));
            if (cached != null) {
                return cached;
            }
        }
        return create(annotationType, method, configuration, attributeName, text);
    }

    public static MappingURLTemplate create(
            final Class<? extends Annotation> annotationType,
            final ForestMethod method,
            final ForestConfiguration configuration,
            final String attributeName,
            final String text) {
        return new MappingURLTemplate(
                URL,
                annotationType,
                attributeName,
                method,
                text,
                configuration.getProperties(),
                method == null ? null : method.getForestParameters());
    }


    public MappingURLTemplate(int type, Class<? extends Annotation> annotationType, String attributeName, ForestMethod<?> forestMethod, String template, ForestProperties properties, MappingParameter[] parameters) {
        super(type, annotationType, attributeName, forestMethod, template, parameters);
    }

    @Override
    public String render(VariableScope scope, Object[] args) {
        return super.render(scope, args);
    }

    public ForestURL render(VariableScope scope, Object[] args, ForestQueryMap queries) {
        return render(isConstant ? ForestURL.emptyURL() : new ForestDynamicURL(this), scope, args, queries);
    }

    public ForestURL render(ForestURL url, VariableScope scope, Object[] args, ForestQueryMap queries) {
        return render(url, scope, args, queries, true);
    }

    public ForestURL render(ForestURL url, VariableScope scope, Object[] args, ForestQueryMap queries, boolean allowEmptyBrace) {
        String scheme = null;
        StringBuilder userInfo = null;
        String host = null;
        Integer port = null;
        StringBuilder path = null;
        String ref = null;
        StringBuilder urlBuilder = new StringBuilder();

        boolean renderedQuery = false;
        boolean nextIsPort = false;
        boolean renderedPath = false;
        ForestJsonConverter jsonConverter = scope.getConfiguration().getJsonConverter();
        int len = exprList.size();
        StringBuilder builder = new StringBuilder();
        SimpleQueryParameter lastQuery  = null;
        // 区分当前处于 query 参数名阶段（尚未遇到 '='）还是参数值阶段（已遇到 '='），
        // 避免 ?a=1&{k}={v} 或 ?pre_{k}={v} 将 '=' 误拼入参数值
        boolean inQueryValue = false;
        for (int i = 0; i < len; i++) {
            MappingExpr expr = exprList.get(i);
            String exprVal = String.valueOf(renderExpression(scope, jsonConverter, expr, args, allowEmptyBrace, !renderedQuery));
            builder.append(exprVal);
            if (renderedQuery) {
                // 已渲染到查询参数
                if (lastQuery != null && (
                        expr instanceof MappingUrlEncodedExpr)) {
                    if (inQueryValue) {
                        // 在查询参数值位置进行变量引用，保留整段作为单个参数值（含 &/= 将按值编码）
                        Object lastQueryValue = lastQuery.getValue();
                        String queryVal = lastQueryValue == null ? exprVal : lastQueryValue + exprVal;
                        lastQuery.setValue(queryVal);
                    } else {
                        // 在查询参数名位置进行变量引用（如 ?pre_{k}={v}），拼入参数名
                        lastQuery = appendQueryName(queries, lastQuery, exprVal);
                    }
                } else {
                    // 非变量引用，或 lastQuery 已由前一个末尾 '&' 复位
                    if (exprVal.isEmpty()) {
                        continue;
                    }
                    String[] subQueries = exprVal.split("&", -1);
                    int subQueryLen = subQueries.length;
                    int k = 1;
                    if (exprVal.charAt(0) == '&') {
                        // 以 '&' 开头时立即结束上一个查询参数，避免独立 "&" 片段残留旧 lastQuery
                        lastQuery = null;
                        inQueryValue = false;
                    } else {
                        // 非连接符 & 开头
                        String lastQueryPartVal = subQueries[0];
                        if (lastQuery != null) {
                            if (inQueryValue) {
                                // 继续拼接上一个查询参数的值
                                Object lastQueryValue = lastQuery.getValue();
                                String queryVal = lastQueryValue == null ? lastQueryPartVal : lastQueryValue + lastQueryPartVal;
                                lastQuery.setValue(queryVal);
                            } else {
                                // 上一个查询参数仍处于参数名阶段，按首个 '=' 切分键后缀与值前缀
                                int eqIndex = lastQueryPartVal.indexOf('=');
                                if (eqIndex >= 0) {
                                    String keySuffix = lastQueryPartVal.substring(0, eqIndex);
                                    if (!keySuffix.isEmpty()) {
                                        lastQuery = appendQueryName(queries, lastQuery, keySuffix);
                                    }
                                    inQueryValue = true;
                                    String valPrefix = lastQueryPartVal.substring(eqIndex + 1);
                                    if (StringUtils.isNotBlank(valPrefix)) {
                                        lastQuery.setValue(valPrefix);
                                    }
                                } else {
                                    lastQuery = appendQueryName(queries, lastQuery, lastQueryPartVal);
                                }
                            }
                        } else {
                            // 新的查询参数段（首位或紧接末尾 '&' 之后）
                            String[] keyValue = lastQueryPartVal.split("=", 2);
                            if (keyValue.length == 1) {
                                lastQuery = new SimpleQueryParameter(queries, lastQueryPartVal, true);
                                inQueryValue = false;
                            } else {
                                lastQuery = new SimpleQueryParameter(queries, keyValue[0], keyValue[1], true);
                                inQueryValue = true;
                            }
                            queries.addQuery(lastQuery);
                        }
                    }
                    // 解析后续由 '&' 分隔的查询参数；空段（末尾 '&' 或连续 '&&'）仅复位 lastQuery，不插入空参数
                    for ( ; k < subQueryLen; k++) {
                        String queryItem = subQueries[k];
                        if (queryItem.isEmpty()) {
                            lastQuery = null;
                            inQueryValue = false;
                            continue;
                        }
                        String[] keyValue = queryItem.split("=", 2);
                        if (keyValue.length == 1) {
                            lastQuery = new SimpleQueryParameter(queries, queryItem, true);
                            inQueryValue = false;
                        } else {
                            lastQuery = new SimpleQueryParameter(queries, keyValue[0], true);
                            String queryVal = keyValue[1];
                            if (StringUtils.isNotBlank(queryVal)) {
                                lastQuery.setValue(queryVal);
                            }
                            inQueryValue = true;
                        }
                        queries.addQuery(lastQuery);
                    }
                }
            } else {
                // 查询参数前面部分
                int refIndex = exprVal.indexOf('#');
                int queryIndex = exprVal.indexOf('?');
                renderedQuery = ref == null && queryIndex >= 0 && (queryIndex < refIndex || refIndex < 0);

                String baseUrl = renderedQuery ? exprVal.substring(0, queryIndex) : exprVal;
                // 若动态变量在主机位直接传入裸 IPv6 地址（如 http://{host}:{port} 中 host="::1"），自动补全方括号以防冒号误拆
                if (!(expr instanceof MappingString)
                        && !renderedPath && !nextIsPort && scheme != null && host == null
                        && !baseUrl.startsWith("[") && URLUtils.isValidIPv6Address(baseUrl)) {
                    baseUrl = "[" + baseUrl + "]";
                }
                if (!baseUrl.isEmpty() && host != null && !nextIsPort && port == null && path == null) {
                    baseUrl = host + baseUrl;
                    host = null;
                    urlBuilder = new StringBuilder(scheme != null ? scheme + "://" : "");
                }
                urlBuilder.append(baseUrl);
                char[] baseUrlChars = baseUrl.toCharArray();
                int baseLen = baseUrlChars.length;
                char ch;
                StringBuilder subBuilder = new StringBuilder();
                boolean inBracket = false;
                for (int pathCharIndex = 0 ; pathCharIndex < baseLen; pathCharIndex++) {
                    ch = baseUrlChars[pathCharIndex];
                    // IPv6 主机字面量 [...] 保护：括号内冒号一律归入主机，不参与协议/端口/userInfo 拆分
                    if (!renderedPath && ch == '[' && !inBracket && subBuilder.length() == 0 && host == null && !nextIsPort) {
                        inBracket = true;
                        subBuilder.append(ch);
                        if (pathCharIndex + 1 == baseLen && scheme != null) {
                            host = subBuilder.toString();
                            subBuilder = new StringBuilder();
                        }
                        continue;
                    }
                    if (inBracket) {
                        subBuilder.append(ch);
                        if (ch == ']') {
                            inBracket = false;
                            if (pathCharIndex + 1 == baseLen && scheme != null && host == null) {
                                host = subBuilder.toString();
                                subBuilder = new StringBuilder();
                            }
                        } else if (pathCharIndex + 1 == baseLen && scheme != null && host == null) {
                            // 跨模板片段（如 http://[{host}]:8080）暂存未闭合的 IPv6 前缀，待下一片段拼接闭合
                            host = subBuilder.toString();
                            subBuilder = new StringBuilder();
                        }
                        continue;
                    }
                    if (!renderedPath && ch == ':') {
                        if (scheme == null && pathCharIndex + 1 < baseLen
                                && baseUrlChars[pathCharIndex + 1] == '/') {
                            // 解析协议部分
                            scheme = subBuilder.toString();
                            subBuilder = new StringBuilder();
                            pathCharIndex++;
                            ch = baseUrlChars[pathCharIndex];
                            if (ch != '/') {
                                throw new ForestRuntimeException("URI '" + super.render(scope, args) + "' is invalid.");
                            }
                            pathCharIndex++;
                            if (pathCharIndex + 1 < baseLen && baseUrlChars[pathCharIndex + 1] == '/') {
                                do {
                                    pathCharIndex++;
                                } while (pathCharIndex + 1 < baseLen && baseUrlChars[pathCharIndex + 1] == '/');
                            }
                            continue;
                        }
                        if (scheme == null && host == null && isBracketedIPv6(subBuilder)) {
                            // 无协议的 IPv6 带端口形式（如 [::1]:8080/path）
                            host = subBuilder.toString();
                            subBuilder = new StringBuilder();
                            nextIsPort = true;
                        } else if (scheme != null && host == null) {
                            // 解析地址部分
                            boolean hasNext = pathCharIndex + 1 < baseLen;
                            if (!hasNext || (hasNext && Character.isDigit(baseUrlChars[pathCharIndex + 1]))) {
                                host = subBuilder.toString();
                                subBuilder = new StringBuilder();
                                nextIsPort = true;
                            } else if (hasNext && !Character.isDigit(baseUrlChars[pathCharIndex + 1])) {
                                if (userInfo == null) {
                                    userInfo = new StringBuilder(subBuilder.toString() + ':');
                                } else {
                                    userInfo.append(subBuilder).append(':');
                                }
                                subBuilder = new StringBuilder();
                            }
                        } else if (host != null && port == null) {
                            nextIsPort = true;
                        } else {
                            subBuilder.append(ch);
                        }
                    } else if (!renderedPath && ch == '@') {
                        // 解析用户名密码
                        if (userInfo == null) {
                            if (host != null) {
                                userInfo = new StringBuilder(host);
                                host = null;
                            } else {
                                userInfo = new StringBuilder();
                            }
                        }
                        if (nextIsPort) {
                            userInfo.append(':');
                            // 纯数字密码后遇到 '@' 时必须复位端口状态，防止后续主机（含 IPv6）被误当成端口
                            nextIsPort = false;
                        }
                        userInfo.append(subBuilder);
                        subBuilder = new StringBuilder();
                    } else if (ch == '/' || pathCharIndex + 1 == baseLen) {
                        if (ch != '/') {
                            subBuilder.append(ch);
                        }
                        if (!renderedPath && nextIsPort && port == null) {
                            // 解析端口号
                            try {
                                port = Integer.parseInt(subBuilder.toString());
                                subBuilder = new StringBuilder();
                                nextIsPort = false;
                                if (ch == '/') {
                                    pathCharIndex--;
                                    renderedPath = true;
                                }
                            } catch (NumberFormatException e) {
                                if (scheme == null) {
                                    // 无协议且端口非法（如 [::1]:abc），与后续无协议路径回退保持一致，避免抛未捕获 NumberFormatException
                                    final String fallback = (host != null ? host + ":" : "") + subBuilder + (ch == '/' ? "/" : "");
                                    host = null;
                                    nextIsPort = false;
                                    subBuilder = new StringBuilder();
                                    if (path == null) {
                                        path = new StringBuilder(fallback);
                                    } else {
                                        path.append(fallback);
                                    }
                                    renderedPath = true;
                                } else {
                                    throw new ForestRuntimeException("URI '" + super.render(scope, args) + "' is invalid.", e);
                                }
                            }
                        } else if ((scheme != null && host == null)
                                || (scheme == null && host == null && !renderedPath && ch == '/'
                                    && isBracketedIPv6(subBuilder))) {
                            // 解析地址部分（含无协议 IPv6 路径形式如 [::1]/path）
                            host = subBuilder.toString();
                            subBuilder = new StringBuilder();
                            if (ch == '/') {
                                pathCharIndex--;
                                renderedPath = true;
                            }
                        } else {
                            if (ch == '/') {
                                subBuilder.append(ch);
                                renderedPath = true;
                            }
                            if (renderedPath) {
                                if (path == null) {
                                    path = new StringBuilder(subBuilder.toString());
                                } else {
                                    path.append(subBuilder.toString());
                                }
                                subBuilder = new StringBuilder();
                            }
                        }
                    } else {
                        subBuilder.append(ch);
                    }
                }
                if (refIndex > queryIndex) {
                    String[] group = exprVal.split("#", 2);
                    exprVal = group[0];
                    ref = group[1];
                }
                if (renderedQuery) {
                    if (queryIndex + 1 < exprVal.length()) {
                        String queryStr = exprVal.substring(queryIndex + 1);
                        // 使用 split("&", -1) 保留末尾 '&' 语义：遇到空段时复位 lastQuery，防止后续模板变量黏连进前一个参数值
                        String[] queryItems = queryStr.split("&", -1);
                        for (String queryItem : queryItems) {
                            if (queryItem.isEmpty()) {
                                lastQuery = null;
                                inQueryValue = false;
                                continue;
                            }
                            String[] keyValue = queryItem.split("=", 2);
                            lastQuery = new SimpleQueryParameter(queries, keyValue[0], true);
                            queries.addQuery(lastQuery);
                            if (keyValue.length > 1) {
                                inQueryValue = true;
                                if (StringUtils.isNotBlank(keyValue[1])) {
                                    lastQuery.setValue(keyValue[1]);
                                }
                            } else {
                                inQueryValue = false;
                            }
                        }
                    }
                }
            }
        }
        // 全部分片渲染完毕后，若仍存在未闭合的 IPv6 方括号主机（如 http://[::1:8080/x），显式报错拒绝
        if (host != null && host.startsWith("[") && !host.endsWith("]")) {
            throw new ForestRuntimeException("URI '" + super.render(scope, args) + "' is invalid.");
        }
        if (host == null && StringUtils.isEmpty(path) && StringUtils.isNotEmpty(urlBuilder)) {
            if (scheme == null) {
                String urlStr = urlBuilder.toString();
                if (!urlStr.startsWith("/")) {
                    if (urlStr.startsWith("[")) {
                        // 无协议纯 IPv6 主机（如 [::1] 或 [::1]:8080）
                        int closeBracketIdx = urlStr.indexOf(']');
                        if (closeBracketIdx > 1) {
                            String ipv6Candidate = urlStr.substring(0, closeBracketIdx + 1);
                            if (URLUtils.isValidIPv6Address(ipv6Candidate)) {
                                if (closeBracketIdx + 1 == urlStr.length()) {
                                    host = ipv6Candidate;
                                } else if (urlStr.charAt(closeBracketIdx + 1) == ':') {
                                    try {
                                        port = Integer.valueOf(urlStr.substring(closeBracketIdx + 2));
                                        host = ipv6Candidate;
                                    } catch (Throwable th) {
                                        if (path == null) {
                                            path = new StringBuilder();
                                        }
                                        path.append(builder);
                                    }
                                }
                            }
                        }
                        if (host == null) {
                            if (path == null) {
                                path = new StringBuilder();
                            }
                            path.append(builder);
                        }
                    } else {
                        String[] urlStrGroup = urlStr.split(":");
                        if (urlStrGroup.length > 1) {
                            String urlGroup0 = urlStrGroup[0];
                            String urlGroup1 = urlStrGroup[1];
                            try {
                                port = Integer.valueOf(urlGroup1);
                                host = urlGroup0;
                            } catch (Throwable th) {
                                if (path == null) {
                                    path = new StringBuilder();
                                }
                                path.append(builder);
                            }
                        } else {
                            String urlGroup0 = urlStrGroup[0];
                            if (urlGroup0.equals("localhost") ||
                                    urlGroup0.matches("^(((\\d)|([1-9]\\d)|(1\\d{2})|(2[0-4]\\d)|(25[0-5]))\\.){3}((\\d)|([1-9]\\d)|(1\\d{2})|(2[0-4]\\d)|(25[0-5]))$")) {
                                host = urlGroup0;
                            } else {
                                if (path == null) {
                                    path = new StringBuilder();
                                }
                                path.append(builder);
                            }
                        }
                    }
                }
            } else {
                if (path == null) {
                    path = new StringBuilder();
                }
                path.append(builder);
            }
        }
        if (StringUtils.isNotEmpty(path)) {
            String[] group = path.toString().split("#", 2);
            if (group.length > 1) {
                path = new StringBuilder();
                path.append(group[0]);
                ref = group[1];
            }
        }

        url.setScheme(scheme)
                .setUserInfo(userInfo != null ? userInfo.toString() : null)
                .setHost(host)
                .setPort(port != null ? port : (host != null ? -1 : null))
                .setPath(path != null ? constant(path.toString()) : null)
                .setRef(ref);
        if (listener != null) {
            listener.onChanged(this, url);
        }
        return url;
    }

    /**
     * 在参数名阶段（尚未遇到 '='）向当前最后一个查询参数名追加片段，并同步替换 queries 尾部项。
     */
    private static SimpleQueryParameter appendQueryName(
            final ForestQueryMap queries, final SimpleQueryParameter current, final String suffix) {
        if (StringUtils.isEmpty(suffix)) {
            return current;
        }
        final SimpleQueryParameter merged = new SimpleQueryParameter(queries, current.getName() + suffix, true);
        final List<SimpleQueryParameter> all = queries.queryValues();
        if (!all.isEmpty() && all.get(all.size() - 1) == current) {
            all.set(all.size() - 1, merged);
        } else {
            queries.addQuery(merged);
        }
        return merged;
    }

    private static boolean isBracketedIPv6(CharSequence candidate) {
        return candidate != null
                && candidate.length() > 2
                && candidate.charAt(0) == '['
                && candidate.charAt(candidate.length() - 1) == ']'
                && URLUtils.isValidIPv6Address(candidate.toString());
    }

    @Override
    protected Object postValueRender(Object value, boolean enable) {
        if (value == null || !enable) {
            return value;
        }
        if (value instanceof Collection) {
            Collection collection = (Collection) value;
            int len = collection.size();
            // 使用 JDK 原生 ThreadLocalRandom，避免隐式依赖未声明的 commons-lang3
            int index = len > 0 ? ThreadLocalRandom.current().nextInt(len) : 0;
            return collection.toArray()[index];
        }
        if (value.getClass().isArray()) {
            int len = Array.getLength(value);
            int index = len > 0 ? ThreadLocalRandom.current().nextInt(len) : 0;
            return Array.get(value, index);
        }
        return super.postValueRender(value, enable);
    }
}
