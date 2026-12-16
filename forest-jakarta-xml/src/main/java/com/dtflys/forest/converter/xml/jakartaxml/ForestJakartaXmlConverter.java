package com.dtflys.forest.converter.xml.jakartaxml;

import com.dtflys.forest.converter.ConvertOptions;
import com.dtflys.forest.converter.xml.ForestXmlConverter;
import com.dtflys.forest.exceptions.ForestConvertException;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestBody;
import com.dtflys.forest.http.ForestRequestBody;
import com.dtflys.forest.http.body.BinaryRequestBody;
import com.dtflys.forest.http.body.ObjectRequestBody;
import com.dtflys.forest.http.body.StringRequestBody;
import com.dtflys.forest.utils.ForestDataType;
import com.dtflys.forest.utils.ReflectUtils;
import com.dtflys.forest.utils.StringUtils;

import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.JAXBException;
import jakarta.xml.bind.Marshaller;
import jakarta.xml.bind.Unmarshaller;
import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.lang.reflect.Type;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于 Jakarta JAXB 实现的XML转换器
 *
 * @author gongjun
 * @since 1.5.29
 */
public class ForestJakartaXmlConverter implements ForestXmlConverter {


    private final static Map<Class<?>, JAXBContext> JAXB_CONTEXT_CACHE = new ConcurrentHashMap<>();

    private JAXBContext getJAXBContext(Class<?> clazz) {
        JAXBContext jaxbContext = JAXB_CONTEXT_CACHE.get(clazz);
        if (jaxbContext != null) {
            return jaxbContext;
        }
        try {
            jaxbContext = JAXBContext.newInstance(clazz);
        } catch (JAXBException e) {
            throw new ForestConvertException(this, e);
        }
        JAXB_CONTEXT_CACHE.put(clazz, jaxbContext);
        return jaxbContext;
    }

    @Override
    public String encodeToString(Object obj) {
        if (obj == null) {
            return null;
        }
        if (obj instanceof CharSequence) {
            return obj.toString();
        }
        if (obj instanceof Map || obj instanceof List) {
            throw new ForestRuntimeException("[Forest] Jakarta JAXB XML converter dose not support translating instance of java.util.Map or java.util.List");
        }
        try {
            JAXBContext jaxbContext = getJAXBContext(obj.getClass());
            StringWriter writer = new StringWriter();
            createMarshaller(jaxbContext, "UTF-8").marshal(obj, writer);
            return writer.toString();
        } catch (JAXBException e) {
            throw new ForestConvertException(this, e);
        }

    }

    private static final int MAX_BYTE_ARRAY_SIZE = Integer.MAX_VALUE - 8;

    private static boolean isBinaryBody(final ForestRequestBody item) {
        return item instanceof BinaryRequestBody
                || (item != null && item.getDefaultBodyType() == ForestDataType.BINARY);
    }

    @Override
    public byte[] encodeRequestBody(ForestBody body, Charset charset, ConvertOptions options) {
        final Charset cs = charset != null ? charset : StandardCharsets.UTF_8;
        if (body == null || body.isEmpty()) {
            return new byte[0];
        }
        // 单项二进制体直接透传原始字节（支持 Content-Encoding: gzip + byte[] / InputStream 等场景）
        if (body.size() == 1 && isBinaryBody(body.get(0))) {
            final byte[] bytes = body.get(0).getByteArray();
            return bytes != null ? bytes : new byte[0];
        }
        boolean hasBinary = false;
        for (ForestRequestBody item : body) {
            if (isBinaryBody(item)) {
                hasBinary = true;
                break;
            }
        }
        if (!hasBinary) {
            StringBuilder builder = new StringBuilder();
            for (ForestRequestBody item : body) {
                if (item instanceof ObjectRequestBody) {
                    Object obj = ((ObjectRequestBody) item).getObject();
                    String text = encodeToString(obj);
                    if (text != null) {
                        builder.append(text);
                    }
                } else if (item instanceof StringRequestBody) {
                    String content = ((StringRequestBody) item).getContent();
                    if (content != null) {
                        builder.append(content);
                    }
                }
            }
            return builder.toString().getBytes(cs);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        long total = 0L;
        for (ForestRequestBody item : body) {
            byte[] chunk = null;
            if (isBinaryBody(item)) {
                chunk = item.getByteArray();
            } else if (item instanceof ObjectRequestBody) {
                Object obj = ((ObjectRequestBody) item).getObject();
                String text = encodeToString(obj);
                if (text != null) {
                    chunk = text.getBytes(cs);
                }
            } else if (item instanceof StringRequestBody) {
                String content = ((StringRequestBody) item).getContent();
                if (content != null) {
                    chunk = content.getBytes(cs);
                }
            }
            if (chunk != null && chunk.length > 0) {
                total += chunk.length;
                if (total > MAX_BYTE_ARRAY_SIZE) {
                    throw new ForestRuntimeException(
                            "[Forest] Encoded XML request body exceeds maximum byte[] capacity (" + MAX_BYTE_ARRAY_SIZE + " bytes)");
                }
                out.write(chunk, 0, chunk.length);
            }
        }
        return out.toByteArray();
    }

    @Override
    public <T> T convertToJavaObject(String source, Class<T> targetType) {
        JAXBContext jaxbContext = null;
        try {
            jaxbContext = getJAXBContext(targetType);
            StringReader reader = new StringReader(source);
            return (T) createUnmarshaller(jaxbContext).unmarshal(reader);
        } catch (JAXBException e) {
            throw new ForestConvertException(this, e);
        }

    }


    @Override
    public <T> T convertToJavaObject(String source, Type targetType) {
        Class clazz = ReflectUtils.toClass(targetType);
        return (T) convertToJavaObject(source, clazz);
    }

    @Override
    public <T> T convertToJavaObject(byte[] source, Class<T> targetType, Charset charset) {
        String str = StringUtils.fromBytes(source, charset);
        return (T) convertToJavaObject(str, targetType);

    }

    @Override
    public <T> T convertToJavaObject(byte[] source, Type targetType, Charset charset) {
        Class clazz = ReflectUtils.toClass(targetType);
        return (T) convertToJavaObject(source, clazz, charset);
    }


    public Marshaller createMarshaller(JAXBContext jaxbContext, String encoding) {
        try {
            Marshaller marshaller = jaxbContext.createMarshaller();
            marshaller.setProperty(Marshaller.JAXB_FORMATTED_OUTPUT, Boolean.TRUE);

            if (StringUtils.isNotEmpty(encoding)) {
                marshaller.setProperty(Marshaller.JAXB_ENCODING, encoding);
            }
            return marshaller;
        } catch (JAXBException e) {
            throw new ForestRuntimeException(e);
        }
    }

    public Unmarshaller createUnmarshaller(JAXBContext jaxbContext) {
        try {
            return jaxbContext.createUnmarshaller();
        } catch (JAXBException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public ForestDataType getDataType() {
        return ForestDataType.XML;
    }

}
