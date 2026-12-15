package com.dtflys.forest.utils;

import com.dtflys.forest.exceptions.ForestRuntimeException;

import java.io.UnsupportedEncodingException;
import java.net.IDN;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * @author gongjun[jun.gong@thebeastshop.com]
 * @since 2017-05-17 16:35
 */
public final class URLUtils {

    private static final Pattern IP_ADDRESS_PATTERN = Pattern.compile(
            "([0-9a-fA-F]*:[0-9a-fA-F:.]*)|([\\d.]+)");


    private URLUtils() {
    }

    /**
     * 判断字符串是否是一个URL
     *
     * @param str 被判断的字符串
     * @return {@code true}: 是URL, {@code false}: 不是URL
     */
    public static boolean isURL(String str) {
        return hasProtocol(str) || str.startsWith("file:/");
    }


    /**
     * URL字符串中是否包含HTTP协议部分
     *
     * @param url 需要被判断的URL字符串
     * @return {@code true}: 包含HTTP协议, {@code false}: 不包含
     */
    public static boolean hasProtocol(String url) {
        int len = url.length();
        for (int i = 0; i < len; i++) {
            char ch = url.charAt(i);
            if (ch == ':') {
                String protocol = url.substring(0, i);
                if (i + 1 >= len) {
                    return false;
                }
                char nc = url.charAt(i + 1);
                if (nc == '/') {
                    return isValidProtocol(protocol);
                }
            }
        }
        return false;
    }

    /**
     * 判断字符数组是否为合法的HTTP协议头
     *
     * @param charArray 需要被判断的字符数组
     * @return {@code true}: 是合法的HTTP协议头, {@code false}: 不是合法的HTTP协议头
     */
    private static boolean isValidProtocol(char[] charArray) {
        if (charArray.length < 1) {
            return false;
        }
        for (int i = 0; i < charArray.length; i++) {
            char ch = charArray[i];
            if (!Character.isAlphabetic(ch)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 判断字符串是否为合法的HTTP协议头
     *
     * @param protocol 需要被判断的HTTP协议头字符串
     * @return {@code true}: 是合法的HTTP协议头, {@code false}: 不是合法的HTTP协议头
     */
    private static boolean isValidProtocol(String protocol) {
        return isValidProtocol(protocol.toCharArray());
    }

    /**
     * 判断字符串是否为合法的IP地址（支持 IPv4、裸 IPv6 与带方括号的 IPv6 字面量）
     * 
     * @param ipAddress 需要被判断的IP地址字符串
     * @return {@code true}: 是合法的IP地址, {@code false}: 不是合法的IP地址
     */
    public static boolean isValidIPAddress(String ipAddress) {
        if (StringUtils.isEmpty(ipAddress)) {
            return false;
        }
        if (ipAddress.startsWith("[") && ipAddress.endsWith("]")) {
            return isValidIPv6Address(ipAddress);
        }
        return IP_ADDRESS_PATTERN.matcher(ipAddress).matches();
    }

    /**
     * 判断字符串是否为合法的 IPv6 字面量（兼容 [::1] 与 ::1，纯字面量预检不触发 DNS 解析）
     *
     * @param host 主机名字符串
     * @return {@code true}: 合法 IPv6 地址
     */
    public static boolean isValidIPv6Address(String host) {
        if (StringUtils.isBlank(host)) {
            return false;
        }
        String candidate = host.trim();
        if (candidate.startsWith("[") && candidate.endsWith("]")) {
            if (candidate.length() <= 2) {
                return false;
            }
            candidate = candidate.substring(1, candidate.length() - 1);
        }
        int zoneIndex = candidate.indexOf('%');
        String addrPart = zoneIndex >= 0 ? candidate.substring(0, zoneIndex) : candidate;
        if (addrPart.isEmpty()) {
            return false;
        }
        int colonCount = 0;
        for (int i = 0; i < addrPart.length(); i++) {
            char c = addrPart.charAt(i);
            if (c == ':') {
                colonCount++;
            } else if (!((c >= '0' && c <= '9')
                    || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F')
                    || c == '.')) {
                return false;
            }
        }
        if (colonCount < 2) {
            return false;
        }
        try {
            return InetAddress.getByName(addrPart) != null;
        } catch (UnknownHostException e) {
            return false;
        }
    }

    /**
     * 规范化写入 URL authority 的主机名：
     * 裸 IPv6 地址（如 ::1、2001:db8::1）自动补充 RFC 3986 方括号为 [::1]；已带方括号或域名/IPv4 原样返回
     *
     * @param host 主机名
     * @return 适合拼接到 URL authority 的主机名
     */
    public static String formatHostForAuthority(String host) {
        if (StringUtils.isEmpty(host)) {
            return host;
        }
        if (host.startsWith("[") && host.endsWith("]")) {
            return host;
        }
        if (host.indexOf(':') >= 0 && isValidIPv6Address(host)) {
            return "[" + host + "]";
        }
        return host;
    }

    /**
     * 判断字符串是否为合法的URL
     *
     * @param url 被判断的URL字符串
     * @return {@code true}: 合法, {@code false}: 不合法
     */
    public static boolean isValidUrl(String url) {
        return hasProtocol(url);
    }


    /**
     * 判断域名是否匹配
     * <p>域名相等或是父子域名关系则匹配，否则不匹配
     * 
     * @param mainDomain 主域名
     * @param subDomain 子域名
     * @return {@code true}: 匹配, {@code false}: 不匹配
     */
    public static boolean matchDomain(String mainDomain, String subDomain) {
        if (mainDomain == null || subDomain == null) {
            return false;
        }
        final String normalizedMain = mainDomain.toLowerCase(Locale.US);
        final String normalizedSub = subDomain.toLowerCase(Locale.US);

        if (normalizedMain.equals(normalizedSub)) {
            // 'a.com' 匹配 'a.com'（忽略大小写）
            return true;
        }

        // 兼容 IPv6 不同书写形式（如 [::1] 与 ::1 / 0:0:0:0:0:0:0:1）
        if (isValidIPv6Address(normalizedMain) && isValidIPv6Address(normalizedSub)) {
            final String canonicalMain = getValidHost(normalizedMain);
            final String canonicalSub = getValidHost(normalizedSub);
            return canonicalMain != null && canonicalMain.equals(canonicalSub);
        }

        if (normalizedMain.endsWith(normalizedSub)
                && normalizedMain.charAt(normalizedMain.length() - normalizedSub.length() - 1) == '.'
                && !isValidIPAddress(normalizedMain)) {
            // 'a.com' 匹配 'www.a.com'
            return true;
        }

        return false;
    }
    

    public static void checkBaseURL(String baseUrl) {
        if (!hasProtocol(baseUrl)) {
            throw new ForestRuntimeException("base url has no protocol: " + baseUrl);
        }
    }

    public static String getValidBaseURL(final String baseUrl) {
        final char[] chars = baseUrl.toCharArray();
        final int len = chars.length;
        final int lastIndex = len - 1;
        if ('/' == chars[lastIndex]) {
            int i = lastIndex;
            do {
                final char ch = chars[i];
                if (ch != '/') {
                    break;
                }
                i--;
            } while (i > 0);
            return baseUrl.substring(0, i + 1);
        }
        return baseUrl;
    }


    /**
     * 获取合法的URL字符串
     * <p>若 uri 参数不合法，即不包含协议头以及域名/主机名/ip地址部分，则和 baseURL 参数进行合并
     * <p>若 uri 参数已经是一个合法的URL字符串，则直接返回
     *
     * @param baseURL 根URL字符串
     * @param uri URL字符串
     * @return 合法的URL字符串
     */
    public static String getValidURL(String baseURL, String uri) {
        if (StringUtils.isNotEmpty(baseURL) && !URLUtils.hasProtocol(baseURL)) {
            baseURL = "http://" + baseURL;
        }

        if (!URLUtils.hasProtocol(uri)) {
            if (StringUtils.isNotEmpty(baseURL)) {
                if (StringUtils.isBlank(uri)) {
                    return baseURL;
                }
                if (baseURL.endsWith("/")) {
                    baseURL = getValidBaseURL(baseURL);
                }
                if (!uri.startsWith("/")) {
                    uri = "/" + uri;
                }
                return baseURL + uri;
            }
            else {
                return  "http://" + uri;
            }
        }
        return uri;
    }

    /**
     * 判断端口号是否为空
     *
     * @param port 端口号
     * @return {@code true}: 空端口, {@code false}: 不为空
     */
    public static boolean isNonePort(Integer port) {
        return port == null || port < 0;
    }

    /**
     * 判断端口号是否不为空
     *
     * @param port 端口号
     * @return {@code true}: 不为空, {@code false}: 空端口
     */
    public static boolean isNotNonePort(Integer port) {
        return !isNonePort(port);
    }


    /**
     * 强制URL Encoding编码
     *
     * @param content 需要编码的原字符串
     * @param encode 编码字符集
     * @return URL Encoding编码结果字符串
     */
    public static String allEncode(String content, String encode) {
        return URLEncoder.ALL.encode(content, encode);
    }


    /**
     * 进行用户验证信息的URL Encoding编码
     *
     * @param content 需要编码的原字符串
     * @param encode 编码字符集
     * @return URL Encoding编码结果字符串
     */
    public static String userInfoEncode(String content, String encode) {
        return URLEncoder.USER_INFO.encode(content, encode);
    }


    /**
     * 进行URI路径的URL Encoding编码
     *
     * @param content 需要编码的原字符串
     * @param encode 编码字符集
     * @return URL Encoding编码结果字符串
     */
    public static String pathEncode(String content, String encode) {
        return URLEncoder.PATH.encode(content, encode);
    }

    /**
     * 进行URI ref的URL Encoding编码
     *
     * @param content 需要编码的原字符串
     * @param encode 编码字符集
     * @return URL Encoding编码结果字符串
     */
    public static String refEncode(String content, String encode) {
        return URLEncoder.PATH.encode(content, encode);
    }


    /**
     * 进行查询参数值部分的URL Encoding编码
     *
     * @param content 需要编码的原字符串
     * @param encode 编码字符集
     * @return URL Encoding编码结果字符串
     */
    public static String queryValueEncode(String content, String encode) {
        return URLEncoder.QUERY_VALUE.encode(content, encode);
    }

    /**
     * 进行 (带不转义大括号的) 查询参数值部分的URL Encoding编码
     *
     * @param content 需要编码的原字符串
     * @param encode 编码字符集
     * @return URL Encoding编码结果字符串
     */
    public static String queryValueWithBraceEncode(String content, String encode) {
        return URLEncoder.QUERY_VALUE_WITH_BRACE.encode(content, encode);
    }



    /**
     * 进行URL Encoding编码
     * <p>该方法不会强制进行编码，即某些不需要编码的情况就不会去做URL Encoding
     * <p>如一个合法的URL字符串就不会被编码
     *
     * @param content 需要编码的原字符串
     * @param charset 编码字符集
     * @return URL Encoding编码结果字符串
     * @throws UnsupportedEncodingException 编码过程中可能抛出的异常
     */
    public static String encode(String content, String charset) throws UnsupportedEncodingException {
        if (content == null) {
            return null;
        }
        if (isEncoded(content)) {
            return content;
        }
        if (hasProtocol(content)) {
            String[] group = content.split("\\?");
            if (group.length > 1) {
                String query = group[1];
                String[] queries = query.split("&");
                if (queries.length > 1) {
                    return URLEncoder.PATH.encode(content, charset);
                }
            }
            return content;
        }
        return URLEncoder.PATH.encode(content, charset);
    }

    /**
     * 判断字符串是否已被URL Encoding编码过
     *
     * @param content 被判断的原字符串
     * @return {@code true}: 被编码过, {@code false}: 未被编码过
     */
    public static boolean isEncoded(String content) {
        char[] chars = content.toCharArray();
        int len = chars.length;
        for (int i = 0; i < len - 1; i++) {
            char ch = chars[i];
            if (ch == '%') {
                char nc = chars[i + 1];
                if (Character.isDigit(nc)
                        || nc == 'A'
                        || nc == 'B'
                        || nc == 'C'
                        || nc == 'D'
                        || nc == 'E'
                        || nc == 'F') {
                    return true;
                }
            }
        }
        return false;
    }

    public static String getValidHost(String host) {
        if (!host.contains(":")) {
            try {
                String result = IDN.toASCII(host).toLowerCase(Locale.US);
                if (result.isEmpty()) {
                    return null;
                } else {
                    return checkHostnameAsciiCodesIsValid(result) ? result : null;
                }
            } catch (IllegalArgumentException var3) {
                return null;
            }
        } else {
            if (!isValidIPv6Address(host)) {
                return null;
            }
            InetAddress inetAddress = host.startsWith("[") && host.endsWith("]") ?
                    parseIPv6(host, 1, host.length() - 1) :
                    parseIPv6(host, 0, host.length());
            if (inetAddress == null) {
                return null;
            } else {
                byte[] address = inetAddress.getAddress();
                if (address.length == 16) {
                    return inetAddress.getHostAddress();
                } else if (address.length == 4) {
                    return inetAddress.getHostAddress();
                } else {
                    throw new AssertionError("Invalid IPv6 address: '" + host + "'");
                }
            }
        }
    }

    private static boolean checkHostnameAsciiCodesIsValid(String hostnameAscii) {
         for(int i = 0; i < hostnameAscii.length(); ++i) {
            final char c = hostnameAscii.charAt(i);
            if (c <= 31 || c >= 127) {
                return false;
            }
            switch (c) {
                case ' ':
                case '[':
                case ']':
                case '@':
                case '%':
                case '#':
                case '/':
                case '?':
                case ':':
                case '\\':
                    return false;
            }
        }
        return true;
    }

    private static InetAddress parseIPv6(String ipv6Address, int start, int end) {
        return parseIPv6(ipv6Address.substring(start, end));
    }

    /**
     * 将IPv6地址字符串转换为InetAddress对象（支持纯 IPv6 及 ::ffff:127.0.0.1 映射地址）
     * 
     * @param ipv6Address IPv6地址字符串（支持完整或压缩格式）
     * @return InetAddress对象，非法时返回 {@code null}
     * @since 1.7.0
     */
    private static InetAddress parseIPv6(String ipv6Address) {
        try {
            return InetAddress.getByName(ipv6Address);
        } catch (UnknownHostException e) {
            return null;
        }
    }


}
