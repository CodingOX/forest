package com.dtflys.forest.backend.body;

import cn.hutool.core.lang.Opt;
import com.dtflys.forest.backend.BodyBuilder;
import com.dtflys.forest.backend.ContentType;
import com.dtflys.forest.converter.ForestEncoder;
import com.dtflys.forest.converter.text.DefaultTextConverter;
import com.dtflys.forest.handler.LifeCycleHandler;
import com.dtflys.forest.http.ForestBody;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestRequestType;
import com.dtflys.forest.multipart.ForestMultipart;
import com.dtflys.forest.utils.ForestDataType;
import com.dtflys.forest.utils.RequestNameValue;
import com.dtflys.forest.utils.StringUtils;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.*;


/**
 * 通用的请求体构造器抽象类
 * @author gongjun[jun.gong@thebeastshop.com]
 * @since 2018-02-27 18:06
 */
public abstract class AbstractBodyBuilder<T> implements BodyBuilder<T> {

    /**
     * 构建请求体
     * @param httpRequest 后端http请求对象
     * @param request Forest请Cont求对象
     * @param lifeCycleHandler 生命周期处理器
     */
    @Override
    public void buildBody(T httpRequest, ForestRequest request, LifeCycleHandler lifeCycleHandler) {
        final ContentType mineContentType = request.mineContentType();
        final String charsetName = mineContentType.getCharsetName();
        final Charset charset = StringUtils.isBlank(charsetName)
                ? Charset.forName(Opt.ofBlankAble(request.charset()).orElse("UTF-8"))
                : Charset.forName(charsetName);
        final boolean mergeCharset = mineContentType.isHasDefinedCharset();
        final String ctypeWithoutParams = mineContentType.toStringWithoutParameters();
        final ForestEncoder encoder = request.getEncoder();
        
        if (encoder != null) {
            byte[] bodyBytes = request.body().encode(encoder, charset);
            bodyBytes = lifeCycleHandler.handleBodyEncode(request, encoder, bodyBytes);
            setBinaryBody(httpRequest, request, charsetName, ctypeWithoutParams, mineContentType, bodyBytes, mergeCharset);
            return;
        }

        final ForestBody reqBody = request.getBody();
        boolean needRequestBody = request.getType().isNeedBody() ||
                !reqBody.isEmpty() ||
                !request.getMultiparts().isEmpty();

        if (needRequestBody && !reqBody.isEmpty()) {
            ForestDataType bodyType = request.bodyType();
            if (bodyType == null || bodyType == ForestDataType.AUTO) {
                if (request.getContentType() == null) {
                    bodyType = reqBody.getBodyType() == null ? reqBody.getDefaultBodyType() : reqBody.getBodyType();
                } else {
                    bodyType = mineContentType.bodyType();
                }
            }
            if (bodyType == ForestDataType.MULTIPART) {
                setFileBody(httpRequest, request, charset, ctypeWithoutParams, lifeCycleHandler);
                return;
            }
            ForestEncoder bodyEncoder = (ForestEncoder) request.getConfiguration().getConverterMap().get(bodyType);
            if (bodyEncoder == null) {
                bodyEncoder = (ForestEncoder) request.getConfiguration().getConverterMap().get(ForestDataType.BINARY);
            }
            byte[] bodyBytes = reqBody.encode(bodyEncoder, charset);
            bodyBytes = lifeCycleHandler.handleBodyEncode(request, bodyEncoder, bodyBytes);
            setBinaryBody(httpRequest, request, charsetName, ctypeWithoutParams, mineContentType, bodyBytes, mergeCharset);
        }
    }

    /**
     * 设置字节数组类型请求体
     * @param httpReq 后端请求对象
     * @param request Forest请求对象
     * @param bytes 字节数组
     * @param charset 字符集
     * @param contentType 数据类型
     * @param mergeCharset 是否合并字符集
     */
    public void setBody(T httpReq, ForestRequest request, byte[] bytes, String charset, String contentType, boolean mergeCharset) {
        if (charset != null) {
            String text = new String(bytes, Charset.forName(charset));
            setStringBody(httpReq, request, text, charset, request.mineContentType(), contentType, mergeCharset);
        } else {
            setBinaryBody(httpReq, request, charset, contentType, request.mineContentType(), bytes, mergeCharset);
        }
    }

    /**
     * 设置字符串请求体
     * @param httpReq 后端请求对象
     * @param request Forest请求对象
     * @param text 字符串文本
     * @param charset 字符集
     * @param contentType 数据类型
     * @param mergeCharset 是否合并字符集
     */
    protected abstract void setStringBody(T httpReq, ForestRequest request, String text, String charset, ContentType mineContentType, String contentType, boolean mergeCharset);


    /**
     * 设置文件请求体
     * @param httpReq 后端请求对象
     * @param request Forest请求对象
     * @param charset 字符集
     * @param contentType 数据类型
     * @param lifeCycleHandler 生命周期处理器
     */
    protected abstract void setFileBody(T httpReq, ForestRequest request, Charset charset, String contentType, LifeCycleHandler lifeCycleHandler);

    /**
     * 设置二进制请求体
     * @param httpReq 后端请求对象
     * @param request Forest请求对象
     * @param charset 字符集
     * @param contentTypeWithoutParams 不带参数的ContentType
     * @param bytes 字节数组
     * @param mergeCharset 合并的字符集
     */
    protected abstract void setBinaryBody(T httpReq,
                                 ForestRequest request,
                                 String charset,
                                 String contentTypeWithoutParams,
                                 ContentType mineContentType,
                                 byte[] bytes,
                                 boolean mergeCharset);

    /**
     * 构造 multipart Content-Disposition 头值（带非 ASCII 文件名双写兼容扩展）。
     * <p>
     * 纯 ASCII 文件名保持标准 {@code filename="..."} 格式；
     * 当文件名包含中文等非 ASCII 字符时，除保留 UTF-8 {@code filename="..."} 外，
     * 同步附加 RFC 5987 扩展参数 {@code filename*=UTF-8''...}（注：RFC 7578 §4.2 不允许在
     * {@code multipart/form-data} 中使用 {@code filename*}，此处作为工程兼容扩展，
     * 用于同时适配按 UTF-8 解析的服务端与按 ISO-8859-1 / RFC 5987 解析的服务端，如 multer/busboy）。
     *
     * @param name     表单字段名
     * @param filename 上传文件名，可为 {@code null}
     * @return 完整的 Content-Disposition 头值
     */
    protected static String buildMultipartContentDisposition(String name, String filename) {
        StringBuilder disposition = new StringBuilder("form-data; name=");
        appendQuotedMultipartString(disposition, name == null ? "" : name);
        if (filename != null) {
            disposition.append("; filename=");
            appendQuotedMultipartString(disposition, filename);
            if (containsNonAscii(filename)) {
                disposition.append("; filename*=UTF-8''");
                disposition.append(encodeRfc5987(filename));
            }
        }
        return disposition.toString();
    }

    /**
     * 对 multipart quoted-string 参数值进行安全转义（参照 RFC 7578 / WHATWG Multipart 规范）。
     */
    private static void appendQuotedMultipartString(StringBuilder target, String key) {
        target.append('"');
        for (int i = 0, len = key.length(); i < len; i++) {
            char ch = key.charAt(i);
            switch (ch) {
                case '\n':
                    target.append("%0A");
                    break;
                case '\r':
                    target.append("%0D");
                    break;
                case '"':
                    target.append("%22");
                    break;
                default:
                    target.append(ch);
                    break;
            }
        }
        target.append('"');
    }

    /**
     * 判断字符串是否包含任意非 ASCII 字符。
     */
    private static boolean containsNonAscii(String value) {
        for (int i = 0, len = value.length(); i < len; i++) {
            if (value.charAt(i) > 0x7F) {
                return true;
            }
        }
        return false;
    }

    /**
     * 按 RFC 5987 Section 3.2.1 规范对文件名执行 UTF-8 百分号编码（仅保留 attr-char，空格编码为 %20）。
     */
    protected static String encodeRfc5987(String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(bytes.length * 3);
        final char[] hex = "0123456789ABCDEF".toCharArray();
        for (byte b : bytes) {
            int c = b & 0xFF;
            if (isRfc5987AttrChar(c)) {
                sb.append((char) c);
            } else {
                sb.append('%');
                sb.append(hex[(c >>> 4) & 0x0F]);
                sb.append(hex[c & 0x0F]);
            }
        }
        return sb.toString();
    }

    private static boolean isRfc5987AttrChar(int c) {
        return (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '!' || c == '#' || c == '$' || c == '&'
                || c == '+' || c == '-' || c == '.' || c == '^'
                || c == '_' || c == '`' || c == '|' || c == '~';
    }

}
