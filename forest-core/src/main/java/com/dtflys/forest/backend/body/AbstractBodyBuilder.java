package com.dtflys.forest.backend.body;

import cn.hutool.core.lang.Opt;
import com.dtflys.forest.backend.BodyBuilder;
import com.dtflys.forest.backend.ContentType;
import com.dtflys.forest.converter.ForestEncoder;
import com.dtflys.forest.converter.text.DefaultTextConverter;
import com.dtflys.forest.handler.LifeCycleHandler;
import com.dtflys.forest.http.ForestBody;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestRequestBody;
import com.dtflys.forest.http.ForestRequestType;
import com.dtflys.forest.http.body.BinaryRequestBody;
import com.dtflys.forest.http.body.ByteArrayRequestBody;
import com.dtflys.forest.http.body.FileRequestBody;
import com.dtflys.forest.http.body.InputStreamRequestBody;
import com.dtflys.forest.http.body.MultipartRequestBody;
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
        // 每次构建请求体前复位上传进度标记，防止复用请求时携带旧状态污染普通下载请求
        request.setUploadProgressEnabled(false);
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
            setBinaryBody(httpRequest, request, charsetName, ctypeWithoutParams, mineContentType, bodyBytes, mergeCharset, lifeCycleHandler);
            return;
        }

        final ForestBody reqBody = request.getBody();
        final boolean hasMultiparts = !request.getMultiparts().isEmpty();
        final boolean isExplicitMultipart = request.getType().isNeedBody()
                && (request.bodyType() == ForestDataType.MULTIPART || mineContentType.isMultipart());
        boolean needRequestBody = request.getType().isNeedBody() ||
                !reqBody.isEmpty() ||
                hasMultiparts;

        if (needRequestBody && (!reqBody.isEmpty() || hasMultiparts || isExplicitMultipart)) {
            ForestDataType bodyType = request.bodyType();
            if (bodyType == null || bodyType == ForestDataType.AUTO) {
                if (request.getContentType() == null) {
                    if (hasMultiparts) {
                        bodyType = ForestDataType.MULTIPART;
                    } else {
                        bodyType = reqBody.getBodyType() == null ? reqBody.getDefaultBodyType() : reqBody.getBodyType();
                    }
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
            setBinaryBody(httpRequest, request, charsetName, ctypeWithoutParams, mineContentType, bodyBytes, mergeCharset, lifeCycleHandler);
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
     * 设置二进制请求体（带生命周期处理器，用于按需包装上传进度监听；默认委派至既有 7 参方法保持 v1.x 子类兼容）
     */
    protected void setBinaryBody(T httpReq,
                                 ForestRequest request,
                                 String charset,
                                 String contentTypeWithoutParams,
                                 ContentType mineContentType,
                                 byte[] bytes,
                                 boolean mergeCharset,
                                 LifeCycleHandler lifeCycleHandler) {
        setBinaryBody(httpReq, request, charset, contentTypeWithoutParams, mineContentType, bytes, mergeCharset);
    }

    /**
     * 统一确保 multipart 请求具备合法 boundary 并同步回写至 {@link ForestRequest}，
     * 避免无显式 Content-Type（如仅设 bodyType=MULTIPART）时抛异常或双后端 boundary 不一致。
     */
    protected static String ensureMultipartBoundary(final ForestRequest request, final String fallbackContentType) {
        String boundary = request.getBoundary();
        if (StringUtils.isNotEmpty(boundary)) {
            return boundary;
        }
        boundary = StringUtils.generateBoundary();
        final String rawContentType = request.getContentType();
        if (StringUtils.isBlank(rawContentType)) {
            String base = ContentType.MULTIPART_FORM_DATA;
            if (StringUtils.isNotBlank(fallbackContentType)) {
                final ContentType parsed = new ContentType(fallbackContentType, StandardCharsets.UTF_8);
                if (parsed.isMultipart() && StringUtils.isNotBlank(parsed.toStringWithoutParameters())) {
                    base = parsed.toStringWithoutParameters();
                }
            }
            request.setContentType(base + "; boundary=" + boundary);
        } else {
            request.setBoundary(boundary);
        }
        return boundary;
    }

    /**
     * 从 Content-Type 中剥离 boundary 参数，同时完整保留 multipart 子类型与其他自定义参数（如 charset / custom-param）
     */
    protected static String stripBoundaryParameter(final String contentType) {
        if (StringUtils.isBlank(contentType)) {
            return "";
        }
        final String[] parts = contentType.split(";");
        final StringBuilder sb = new StringBuilder(parts[0].trim());
        for (int i = 1; i < parts.length; i++) {
            final String segment = parts[i].trim();
            if (segment.isEmpty()) {
                continue;
            }
            final String[] nv = segment.split("=", 2);
            if ("boundary".equalsIgnoreCase(nv[0].trim())) {
                continue;
            }
            sb.append("; ").append(segment);
        }
        return sb.toString();
    }

    /**
     * 统一解析最终生效的 Content-Type 媒体类型字符串：
     * 1) 若调用方（如公开 setBody）显式传入与 mineContentType 基类型不同的 MIME，尊重显式参数；
     * 2) 否则若请求头声明了非空 rawContentType，直接透传以完整保留 domain-name 等自定义参数；
     * 3) 否则回退至显式 MIME 或默认兜底 MIME，并按需附加 charset。
     */
    protected static String resolveEffectiveContentType(
            final ForestRequest request,
            final String explicitContentTypeWithoutParams,
            final ContentType mineContentType,
            final String charset,
            final boolean mergeCharset,
            final String defaultFallback) {
        final String rawContentType = request.getContentType();
        final String mineBase = mineContentType != null ? mineContentType.toStringWithoutParameters() : "";
        final boolean explicitDiffersFromMine = StringUtils.isNotBlank(explicitContentTypeWithoutParams)
                && StringUtils.isNotBlank(mineBase)
                && !explicitContentTypeWithoutParams.equalsIgnoreCase(mineBase);
        if (!explicitDiffersFromMine && StringUtils.isNotBlank(rawContentType)) {
            return rawContentType;
        }
        String ctype = StringUtils.isNotBlank(explicitContentTypeWithoutParams)
                ? explicitContentTypeWithoutParams
                : defaultFallback;
        if (StringUtils.isNotBlank(ctype)
                && mergeCharset
                && StringUtils.isNotBlank(charset)
                && !ctype.toLowerCase(Locale.ROOT).contains("charset=")) {
            ctype = ctype + "; charset=" + charset;
        }
        return ctype;
    }

    /**
     * 判断当前二进制请求体是否应上报上传进度：
     * 仅对非下载请求且属于二进制/文件上传场景启用，避免 @DownloadFile POST JSON 请求误触发上传完成进度。
     */
    protected static boolean shouldReportUploadProgress(final ForestRequest request, final LifeCycleHandler lifeCycleHandler) {
        if (lifeCycleHandler == null || request == null || request.isDownloadFile()) {
            return false;
        }
        if (request.bodyType() == ForestDataType.BINARY) {
            return true;
        }
        final ContentType mineType = request.mineContentType();
        if (mineType != null && mineType.bodyType() == ForestDataType.BINARY) {
            return true;
        }
        final ForestBody body = request.body();
        if (body != null) {
            for (final ForestRequestBody item : body) {
                if (item instanceof BinaryRequestBody
                        || item instanceof FileRequestBody
                        || item instanceof InputStreamRequestBody
                        || item instanceof ByteArrayRequestBody
                        || item instanceof MultipartRequestBody) {
                    return true;
                }
            }
        }
        return false;
    }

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
