package com.dtflys.forest.backend;

import com.dtflys.forest.utils.ForestDataType;
import com.dtflys.forest.utils.StringUtils;

import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * @author gongjun[dt_flys@hotmail.com]
 * @since 2020-08-05 23:42
 */
public class ContentType {

    public final static String APPLICATION_X_WWW_FORM_URLENCODED = "application/x-www-form-urlencoded";
    public final static String APPLICATION_JSON = "application/json";
    public final static String APPLICATION_XML = "application/xml";
    public final static String APPLICATION_OCTET_STREAM = "application/octet-stream";
    public final static String MULTIPART_FORM_DATA = "multipart/form-data";
    public final static String X_WWW_FORM_URLENCODED = "x-www-form-urlencoded";
    public final static String APPLICATION_X_PROTOBUF = "application/x-protobuf";
    public final static String TEXT_EVENT_STREAM = "text/event-stream";

    private final String type;

    private final String subType;
    
   
    private String rawCharset;

    private Charset charset;

    private boolean hasDefinedCharset = false;

    private String definedCharsetName;

    private final Map<String, String> parameters = new LinkedHashMap<>();

    public ContentType(String type) {
        this(type, StandardCharsets.UTF_8);
    }

    public ContentType(String type, String subType) {
        this.type = type;
        this.subType = subType;
    }

    public ContentType(String contentType, Charset defaultCharset) {
        if (contentType == null) {
            this.type = null;
            this.subType = null;
            this.charset = defaultCharset != null ? defaultCharset : StandardCharsets.UTF_8;
            return;
        }
        final String[] group = contentType.split(";");
        final String cty = group[0].trim();
        final String[] strs = cty.split("/", 2);
        this.type = strs[0].trim();
        if (strs.length > 1) {
            this.subType = strs[1].trim();
        } else {
            this.subType = null;
        }
        if (group.length > 1) {
            for (int i = 1; i < group.length; i++) {
                // 按循环下标 i 逐段解析参数，修复原先写死 group[1] 导致第 2 个及以后参数（如 charset）丢失的问题
                final String chartExpr = group[i];
                final String[] expr = chartExpr.split("=", 2);
                if (expr.length > 1) {
                    parameters.put(expr[0], expr[1]);
                    final String charsetLabel = expr[0].trim();
                    if ("charset".equalsIgnoreCase(charsetLabel)) {
                        final String charsetValue = expr[1].trim().replace("\"", "");
                        if (StringUtils.isNotEmpty(charsetValue)) {
                            // 保留 #5 契约：只要头中声明了 charset 即置 hasDefinedCharset=true；
                            // 但仅在 JVM 确认合法后才写 definedCharsetName，非法 charset 安全回退至 defaultCharset 避免下游 Charset.forName 崩溃
                            this.hasDefinedCharset = true;
                            this.rawCharset = charsetValue;
                            try {
                                this.charset = Charset.forName(charsetValue);
                                this.definedCharsetName = charsetValue;
                            } catch (IllegalCharsetNameException | UnsupportedCharsetException ignored) {
                                // 非法或当前 JVM 不支持的 charset 回退到 defaultCharset，避免响应解析抛异常中断
                            }
                        }
                    }
                }
            }
        }
        if (this.charset == null) {
            this.charset = defaultCharset != null ? defaultCharset : StandardCharsets.UTF_8;
        }
    }

    public String getType() {
        return type;
    }

    public String getSubType() {
        return subType;
    }

    public String getRawCharset() {
        return rawCharset;
    }

    public Charset getCharset() {
        return charset;
    }

    public String getCharsetName() {
        if (hasDefinedCharset && StringUtils.isNotEmpty(definedCharsetName)) {
            return definedCharsetName;
        }
        if (charset != null) {
            return charset.name();
        }
        return "UTF-8";
    }

    public boolean isEmpty() {
        return StringUtils.isEmpty(type) && StringUtils.isEmpty(subType);
    }

    public boolean isApplication() {
        return type != null && "application".equalsIgnoreCase(type);
    }

    public boolean isFormUrlEncoded() {
        if (subType == null) {
            return false;
        }
        return isApplication() && X_WWW_FORM_URLENCODED.equalsIgnoreCase(subType);
    }

    public boolean isJson() {
        if (subType == null) {
            return false;
        }
        return subType.toLowerCase(Locale.ROOT).contains("json");
    }

    public boolean isXml() {
        if (subType == null) {
            return false;
        }
        return subType.toLowerCase(Locale.ROOT).contains("xml");
    }

    public boolean isZip() {
        if (subType == null) {
            return false;
        }
        return subType.toLowerCase(Locale.ROOT).contains("zip");
    }

    public boolean isJavaScript() {
        if (subType == null) {
            return false;
        }
        return "javascript".equalsIgnoreCase(subType);
    }


    public boolean isOctetStream() {
        if (subType == null) {
            return false;
        }
        return "octet-stream".equalsIgnoreCase(subType);
    }

    public boolean isOgg() {
        if (subType == null) {
            return false;
        }
        return "ogg".equalsIgnoreCase(subType);
    }

    public boolean isStream() {
        if (subType == null) {
            return false;
        }
        // application/stream+json、application/stream+xml 等结构化文本流不是二进制文件流，避免截断响应文本与连接泄漏
        if (isJson() || isXml()) {
            return false;
        }
        return subType.toLowerCase(Locale.ROOT).contains("stream");
    }

    public boolean isProtobuf() {
        if (subType == null) {
            return false;
        }
        return subType.toLowerCase(Locale.ROOT).contains("protobuf");
    }

    public boolean isBinary() {
        return isMultipart() || isStream() || isImage() || isZip() || isProtobuf();
    }

    public boolean isTorrent() {
        if (subType == null) {
            return false;
        }
        return subType.toLowerCase(Locale.ROOT).endsWith("torrent");
    }

    public boolean isPdf() {
        if (subType == null) {
            return false;
        }
        return "pdf".equalsIgnoreCase(subType);
    }


    public boolean isText() {
        return type != null && "text".equalsIgnoreCase(type);
    }

    public boolean isAudio() {
        return type != null && "audio".equalsIgnoreCase(type);
    }

    public boolean isImage() {
        return type != null && "image".equalsIgnoreCase(type);
    }

    public boolean isMultipart() {
        return type != null && "multipart".equalsIgnoreCase(type);
    }

    public boolean isVideo() {
        return type != null && "video".equalsIgnoreCase(type);
    }

    public boolean canReadAsString() {
        return isJson() || isXml() || isJavaScript() || isText();
    }

    public boolean canReadAsBinaryStream() {
        return isAudio() || isImage() || isMultipart() || isVideo() || isStream() || isPdf() || isZip();
    }

    /**
     * 获取ContentType对应的请求体类型
     * @return 请求体类型, {@link ForestDataType}枚举对象
     */
    public ForestDataType bodyType() {
        if (isFormUrlEncoded()) {
            return ForestDataType.FORM;
        }
        if (isJson()) {
            return ForestDataType.JSON;
        }
        if (isXml()) {
            return ForestDataType.XML;
        }
        if (isMultipart()) {
            return ForestDataType.MULTIPART;
        }
        if (canReadAsBinaryStream()) {
            return ForestDataType.BINARY;
        }
        if (isProtobuf()) {
            return ForestDataType.PROTOBUF;
        }
        return ForestDataType.TEXT;
    }

    @Override
    public String toString() {
        if (isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        if (StringUtils.isNotEmpty(type)) {
            builder.append(type);
        }
        if (StringUtils.isNotEmpty(subType)) {
            builder.append("/").append(subType);
        }
        if (!parameters.isEmpty()) {
            for (Map.Entry<String, String> entry : parameters.entrySet()) {
                builder.append(";")
                        .append(entry.getKey())
                        .append("=")
                        .append(entry.getValue());
            }
        }
        return builder.toString();
    }

    public String toStringWithoutParameters() {
        if (isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        if (StringUtils.isNotEmpty(type)) {
            builder.append(type);
        }
        if (StringUtils.isNotEmpty(subType)) {
            builder.append("/").append(subType);
        }
        return builder.toString();
    }

    public boolean isHasDefinedCharset() {
        return hasDefinedCharset;
    }

    public ContentType definedCharsetName(String charsetName) {
        this.hasDefinedCharset = true;
        this.definedCharsetName = charsetName;
        return this;
    }
}
