package com.dtflys.forest.converter.auto;

import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.converter.ForestConverter;
import com.dtflys.forest.converter.ForestEncoder;
import com.dtflys.forest.converter.json.ForestJsonConverter;
import com.dtflys.forest.converter.protobuf.ForestProtobufConverterManager;
import com.dtflys.forest.exceptions.ForestConvertException;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.utils.ForestDataType;
import com.dtflys.forest.utils.ReflectUtils;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

public class DefaultAutoConverter implements ForestConverter<Object> {

    private final ForestConfiguration configuration;

    private final ForestProtobufConverterManager protobufConverterManager = ForestProtobufConverterManager.getInstance();

    public DefaultAutoConverter(final ForestConfiguration configuration) {
        this.configuration = configuration;
    }


    private <T> T tryConvert(final Object source, final Type targetType, final ForestDataType dataType) {
        ForestConverter converter = configuration.getConverterMap().get(dataType);
        if (dataType == ForestDataType.JSON) {
            configuration.checkDefaultJsonConverterMultiImplWarning();
        }
        return (T) converter.convertToJavaObject(source, targetType);
    }

    private <T> T tryConvert(final InputStream source, final Type targetType, final ForestDataType dataType) {
        return tryConvert(source, targetType, dataType, null);
    }

    private <T> T tryConvert(final InputStream source, final Type targetType, final ForestDataType dataType, final Charset charset) {
        ForestConverter converter = configuration.getConverterMap().get(dataType);
        if (charset != null) {
            return (T) converter.convertToJavaObject(source, targetType, charset);
        }
        return (T) converter.convertToJavaObject(source, targetType);
    }

    private byte[] tryEncodeRequest(final ForestRequest request, final ForestDataType dataType, final Charset charset) {
        ForestConverter converter = configuration.getConverterMap().get(dataType);
        if (converter == null || !(converter instanceof ForestEncoder)) {
            converter = configuration.getConverterMap().get(ForestDataType.TEXT);
        }
        if (converter != null && converter instanceof ForestEncoder) {
            return ((ForestEncoder) converter).encodeRequestBody(request, charset);
        }
        throw new ForestRuntimeException("Cannot resolve encoder '" + dataType.getName() + "'");
    }

    @Override
    public <T> T convertToJavaObject(final Object source, final Type targetType) {
        return convertToJavaObject(source, targetType, null);
    }

    /**
     * 按显式字符集执行自动类型转换，避免依赖平台默认编码（如 Windows GBK）导致中文乱码
     */
    public <T> T convertToJavaObject(final Object source, final Type targetType, final Charset charset) {
        if (source == null) {
            return null;
        }
        if (isVoidType(targetType)) {
            return null;
        }
        Object src = source;
        if (src instanceof InputStream
                || src instanceof byte[]
                || src instanceof File) {
            if (canReadAsBinary(targetType)) {
                // 目标为 InputStream / byte[] / File 时直接委派 BINARY 转换器（返回 InputStream 时不缓冲也不关闭）
                return tryConvert(src, targetType, ForestDataType.BINARY);
            }
            if (protobufConverterManager.isProtobufMessageType(targetType)) {
                if (src instanceof InputStream) {
                    // 走 InputStream 重载直连 Protobuf parser，避免 ForestConverter<byte[]> 桥接方法强转 ClassCastException
                    return tryConvert((InputStream) src, targetType, ForestDataType.PROTOBUF, charset);
                }
                return tryConvert(src, targetType, ForestDataType.PROTOBUF);
            }
            // 其余有限文本/JSON/XML 场景统一按显式字符集读取为字符串并汇聚至下方单一路径，避免流重读与 Gson charset==null NPE
            src = readAsString(src, charset);
        }
        T result = null;
        final Class clazz = ReflectUtils.toClass(targetType);
        if (src instanceof CharSequence) {
            final String str = src.toString();
            if (CharSequence.class.isAssignableFrom(clazz)) {
                return (T) str;
            }
            final String trimmedStr = str.trim();
            if (Object.class.equals(clazz)) {
                // Object.class 仅在首尾闭合为 JSON 对象/数组且通过严格 JSON 语法校验时尝试反序列化，
                // 其余情况（空串、HTML/XML、纯文本或非法 JSON）安全回退原字符串
                if (trimmedStr.length() >= 2
                        && ((trimmedStr.charAt(0) == '{' && trimmedStr.endsWith("}"))
                        || (trimmedStr.charAt(0) == '[' && trimmedStr.endsWith("]")))) {
                    final ForestConverter jsonConverter = configuration.getConverterMap().get(ForestDataType.JSON);
                    if (jsonConverter != null) {
                        configuration.checkDefaultJsonConverterMultiImplWarning();
                    }
                    if (jsonConverter != null
                            && (!(jsonConverter instanceof ForestJsonConverter)
                            || ((ForestJsonConverter) jsonConverter).isStrictValidJson(trimmedStr))) {
                        try {
                            return (T) jsonConverter.convertToJavaObject(trimmedStr, targetType);
                        } catch (Exception ignored) {
                            return (T) str;
                        }
                    }
                }
                return (T) str;
            }
            if (trimmedStr.length() == 0) {
                if (CharSequence.class.isAssignableFrom(clazz)) {
                    return tryConvert(str, targetType, ForestDataType.TEXT);
                }
                return null;
            }
            final char ch = trimmedStr.charAt(0);
            try {
                if (ch == '{' || ch == '[') {
                    result = tryConvert(trimmedStr, targetType, ForestDataType.JSON);
                } else if (ch == '<') {
                    result = tryConvert(trimmedStr, targetType, ForestDataType.XML);
                } else if (Character.isDigit(ch)) {
                    try {
                        result = tryConvert(trimmedStr, targetType, ForestDataType.JSON);
                    } catch (Throwable th) {
                        if (th instanceof Error) {
                            throw (Error) th;
                        }
                        result = tryConvert(src, targetType, ForestDataType.TEXT);
                    }
                } else if ("true".equalsIgnoreCase(trimmedStr)) {
                    if (boolean.class.isAssignableFrom(clazz) || Boolean.class.isAssignableFrom(clazz)) {
                        result = (T) Boolean.TRUE;
                    } else {
                        result = tryConvert(trimmedStr, targetType, ForestDataType.TEXT);
                    }
                } else if ("false".equalsIgnoreCase(trimmedStr)) {
                    if (boolean.class.isAssignableFrom(clazz) || Boolean.class.isAssignableFrom(clazz)) {
                        result = (T) Boolean.FALSE;
                    } else {
                        result = tryConvert(trimmedStr, targetType, ForestDataType.TEXT);
                    }
                } else {
                    result = tryConvert(src, targetType, ForestDataType.TEXT);
                }
            } catch (Throwable th) {
                if (th instanceof Error) {
                    throw (Error) th;
                }
                throw new ForestConvertException(this, th);
            }
        }
        return result;
    }

    @Override
    public <T> T convertToJavaObject(byte[] source, Class<T> targetType, Charset charset) {
        return convertToJavaObject((Object) source, targetType, charset);
    }

    @Override
    public <T> T convertToJavaObject(byte[] source, Type targetType, Charset charset) {
        return convertToJavaObject((Object) source, targetType, charset);
    }

    @Override
    public <T> T convertToJavaObject(InputStream source, Class<T> targetType, Charset charset) {
        return convertToJavaObject((Object) source, (Type) targetType, charset);
    }

    @Override
    public <T> T convertToJavaObject(InputStream source, Type targetType, Charset charset) {
        return convertToJavaObject((Object) source, targetType, charset);
    }


    private boolean canReadAsBinary(Class targetType) {
        if (byte[].class.isAssignableFrom(targetType)
                || InputStream.class.isAssignableFrom(targetType)
                || File.class.isAssignableFrom(targetType)) {
            return true;
        }
        return false;
    }

    private boolean isVoidType(Type targetType) {
        final Class type = ReflectUtils.toClass(targetType);
        return Void.TYPE.isAssignableFrom(type);
    }

    private boolean canReadAsBinary(Type targetType) {
        final Class type = ReflectUtils.toClass(targetType);
        if (byte[].class.isAssignableFrom(type)
                || InputStream.class.isAssignableFrom(type)
                || File.class.isAssignableFrom(type)) {
            return true;
        }
        return false;
    }


    public String readAsString(final Object source) {
        return readAsString(source, null);
    }

    public String readAsString(final Object source, final Charset charset) {
        if (source instanceof byte[]) {
            return bytesToString((byte[]) source, charset);
        }
        if (source instanceof InputStream) {
            return inputStreamToString((InputStream) source, charset);
        }
        if (source instanceof File) {
            return fileToString((File) source, charset);
        }
        throw new ForestRuntimeException("[Forest] cannot read as string from instance of class '" + source.getClass().getName() + "'");
    }

    private String bytesToString(byte[] bytes, Charset charset) {
        final Charset effectiveCharset = charset != null ? charset : StandardCharsets.UTF_8;
        return new String(bytes, effectiveCharset);
    }

    private String inputStreamToString(InputStream inputStream, Charset charset) {
        // 消费输入流转为字符串后主动关闭流，保留原 try-with-resources 关闭归属（与 ResultHandler 幂等关闭兼容）
        try (InputStream in = inputStream) {
            final Charset effectiveCharset = charset != null ? charset : StandardCharsets.UTF_8;
            return IOUtils.toString(in, effectiveCharset);
        } catch (IOException e) {
            throw new ForestRuntimeException(e);
        }
    }

    public String fileToString(File file) {
        return fileToString(file, null);
    }

    public String fileToString(File file, Charset charset) {
        try {
            final Charset effectiveCharset = charset != null ? charset : StandardCharsets.UTF_8;
            return FileUtils.readFileToString(file, effectiveCharset);
        } catch (IOException e) {
            throw new ForestRuntimeException(e);
        }
    }

    @Override
    public ForestDataType getDataType() {
        return ForestDataType.AUTO;
    }

}
