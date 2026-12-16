/*
 * The MIT License (MIT)
 *
 * Copyright (c) 2016 Jun Gong
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package com.dtflys.forest.converter.json;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.JSONReader;
import com.alibaba.fastjson2.JSONWriter;
import com.alibaba.fastjson2.TypeReference;
import com.alibaba.fastjson2.annotation.JSONField;
import com.dtflys.forest.converter.ConvertOptions;
import com.dtflys.forest.exceptions.ForestConvertException;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.Lazy;
import com.dtflys.forest.utils.ForestDataType;
import com.dtflys.forest.utils.NameUtils;
import com.dtflys.forest.utils.RecordUtils;
import com.dtflys.forest.utils.ReflectUtils;
import com.dtflys.forest.utils.StringUtils;

import java.io.InputStream;
import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;


/**
 * 使用Fastjson实现的消息转换实现类
 * @author gongjun
 * @since 2016-05-30
 */
public class ForestFastjson2Converter implements ForestJsonConverter {

    private static final Set<Charset> SUPPORTED_CHARSETS = new HashSet<>();


    static {
        SUPPORTED_CHARSETS.add(StandardCharsets.UTF_8);
        SUPPORTED_CHARSETS.add(StandardCharsets.UTF_16);
        SUPPORTED_CHARSETS.add(StandardCharsets.UTF_16BE);
        SUPPORTED_CHARSETS.add(StandardCharsets.UTF_16LE);
        SUPPORTED_CHARSETS.add(StandardCharsets.US_ASCII);
        SUPPORTED_CHARSETS.add(StandardCharsets.ISO_8859_1);
    }


    private final List<JSONWriter.Feature> writerFeatures = new LinkedList<>();

    private final List<JSONReader.Feature> readFeatures = new LinkedList<>();

    /** 日期格式 */
    private String dateFormat;


    public List<JSONWriter.Feature> getWriterFeatures() {
        return writerFeatures;
    }

    public List<JSONReader.Feature> getReadFeatures() {
        return readFeatures;
    }

    public ForestFastjson2Converter() {
    }

    public void addWriterFeature(final JSONWriter.Feature feature) {
        this.writerFeatures.add(feature);
    }

    public void addReadFeature(final JSONReader.Feature feature) {
        this.readFeatures.add(feature);
    }

    private JSONReader.Feature[] getReadFeatureArray() {
        return readFeatures.toArray(new JSONReader.Feature[0]);
    }

    private JSONWriter.Feature[] getWriterFeatureArray() {
        return writerFeatures.toArray(new JSONWriter.Feature[0]);
    }

    @Override
    public <T> T convertToJavaObject(InputStream source, Class<T> targetType, Charset charset) {
        try {
            return JSON.parseObject(source, charset, targetType);
        } catch (Throwable th) {
            throw new ForestConvertException(this, th);
        }
    }


    @Override
    public <T> T convertToJavaObject(InputStream source, Type targetType, Charset charset) {
        try {
            return JSON.parseObject(source, charset, targetType);
        } catch (Throwable th) {
            throw new ForestConvertException(this, th);
        }
    }

    @Override
    public <T> T convertToJavaObject(final String source, final Type targetType) {
        try {
            return JSON.parseObject(source, targetType, getReadFeatureArray());
        } catch (Throwable th) {
            throw new ForestConvertException(this, th);
        }
    }

    @Override
    public <T> T convertToJavaObject(final byte[] source, final Class<T> targetType, final Charset charset) {
        try {
            return JSON.parseObject(
                    source,
                    0,
                    source.length,
                    charset != null ? charset : StandardCharsets.UTF_8,
                    targetType,
                    readFeatures.toArray(new JSONReader.Feature[0]));
        } catch (Throwable th) {
            throw new ForestConvertException(this, th);
        }
    }

    @Override
    public <T> T convertToJavaObject(final byte[] source, final Type targetType, final Charset charset) {
        try {
            final Charset cs = SUPPORTED_CHARSETS.contains(charset) ? charset : StandardCharsets.UTF_8;
            return JSON.parseObject(source, 0, source.length,  cs, targetType);
        } catch (Throwable th) {
            throw new ForestConvertException(this, th);
        }
    }

    public <T> T convertToJavaObject(final String source, final TypeReference<T> typeReference) {
        try {
            return JSON.parseObject(source, typeReference);
        } catch (Throwable th) {
            throw new ForestConvertException(this, th);
        }
    }

    private String parseToString(final Object obj) {
        return JSON.toJSONString(obj, dateFormat, getWriterFeatureArray());
    }

    @Override
    public String encodeToString(final Object obj) {
        if (obj instanceof CharSequence) {
            obj.toString();
        }
        try {
            return parseToString(obj);
        } catch (Throwable th) {
            throw new ForestRuntimeException(th);
        }
    }

    @Override
    public Map<String, Object> convertObjectToMap(final Object obj, final ForestRequest request, final ConvertOptions options) {
        if (obj == null) {
            return null;
        }
        if (obj instanceof Map) {
            final Map objMap = (Map) obj;
            final Map<String, Object> newMap = new LinkedHashMap<>(objMap.size());
            for (final Object key : objMap.keySet()) {
                final String name = String.valueOf(key);
                if (options != null && options.shouldExclude(name)) {
                    continue;
                }
                final Object val = objMap.get(key);
                if (!Lazy.isEvaluatingLazyValue(val, request)) {
                    if (options != null) {
                        final Object evalValue = options.getValue(val, request);
                        if (!options.shouldIgnore(evalValue)) {
                            newMap.put(name, evalValue);
                        }
                    } else {
                        newMap.put(name, val);
                    }
                }
            }
            return newMap;
        }
        if (obj instanceof CharSequence) {
            return convertToJavaObject(obj.toString(), LinkedHashMap.class);
        }
        final JSONObject jsonObject = (JSONObject) Optional.ofNullable(JSON.toJSON(obj)).orElse(new JSONObject());
        // fastjson2 2.0.6x 的 JSON.toJSON(obj) 会把 Lazy Lambda 属性误转为含循环引用的 JSONObject，
        // 此处按 ForestJacksonConverter 的策略通过公开 getter 还原原始 Lazy 实例后再执行延迟求值，保证对新旧 fastjson2 均兼容
        final Map<String, Object> lazyProps = extractLazyProperties(obj, jsonObject, options);
        final Map<String, Object> map = new LinkedHashMap<>();
        if (!jsonObject.isEmpty()) {
            for (final Map.Entry<String, Object> entry : jsonObject.entrySet()) {
                final String name = entry.getKey();
                if (options != null && options.shouldExclude(name)) {
                    continue;
                }
                final Object value = lazyProps.containsKey(name) ? lazyProps.get(name) : entry.getValue();
                if (!Lazy.isEvaluatingLazyValue(value, request)) {
                    if (options != null) {
                        final Object evalValue = options.getValue(value, request);
                        if (!options.shouldIgnore(evalValue)) {
                            map.put(name, evalValue);
                        }
                    } else {
                        map.put(name, value);
                    }
                }
            }
        }
        return map;
    }

    /**
     * 仅针对实际参与序列化且未被排除的公开无参 getter 提取 POJO 上的 {@link Lazy} 属性，
     * 避免调用非公开/静态/已排除 getter，并兼容 {@code @JSONField(name / serialize)} 别名配置
     */
    private static Map<String, Object> extractLazyProperties(
            final Object obj, final JSONObject jsonObject, final ConvertOptions options) {
        if (jsonObject.isEmpty()) {
            return Collections.emptyMap();
        }
        final Class<?> objClass = obj.getClass();
        Map<String, Object> lazyProps = null;
        if (RecordUtils.isRecord(objClass)) {
            // 兼容 JDK 16+ record 的无 get 前缀 Lazy 组件访问器
            for (final RecordUtils.RecordComponentMeta component : RecordUtils.getRecordComponents(objClass)) {
                final Method accessor = component.getAccessor();
                if (accessor == null || !Lazy.class.isAssignableFrom(accessor.getReturnType())) {
                    continue;
                }
                final String serializedName = resolveSerializedPropertyName(objClass, accessor, component.getName());
                if (serializedName == null || !jsonObject.containsKey(serializedName)) {
                    continue;
                }
                if (options != null && options.shouldExclude(serializedName)) {
                    continue;
                }
                final Object val = component.getValue(obj);
                if (val instanceof Lazy) {
                    if (lazyProps == null) {
                        lazyProps = new LinkedHashMap<>();
                    }
                    lazyProps.put(serializedName, val);
                }
            }
            return lazyProps != null ? lazyProps : Collections.emptyMap();
        }
        final Method[] methods = objClass.getMethods();
        for (final Method method : methods) {
            final int modifiers = method.getModifiers();
            if (!Modifier.isPublic(modifiers) || Modifier.isStatic(modifiers)) {
                continue;
            }
            if (!Lazy.class.isAssignableFrom(method.getReturnType()) || method.getParameterCount() != 0) {
                continue;
            }
            final String methodName = method.getName();
            if (!NameUtils.isGetter(methodName)) {
                continue;
            }
            final String propName = NameUtils.propNameFromGetter(methodName);
            if (StringUtils.isEmpty(propName)) {
                continue;
            }
            final String serializedName = resolveSerializedPropertyName(objClass, method, propName);
            if (serializedName == null || !jsonObject.containsKey(serializedName)) {
                continue;
            }
            if (options != null && options.shouldExclude(serializedName)) {
                continue;
            }
            try {
                if (!Modifier.isPublic(method.getDeclaringClass().getModifiers())) {
                    try {
                        method.setAccessible(true);
                    } catch (RuntimeException ignored) {
                        continue;
                    }
                }
                final Object val = method.invoke(obj);
                if (val instanceof Lazy) {
                    if (lazyProps == null) {
                        lazyProps = new LinkedHashMap<>();
                    }
                    lazyProps.put(serializedName, val);
                }
            } catch (IllegalAccessException | InvocationTargetException e) {
                throw new ForestRuntimeException(e);
            }
        }
        return lazyProps != null ? lazyProps : Collections.emptyMap();
    }

    private static String resolveSerializedPropertyName(final Class<?> objClass, final Method getter, final String propName) {
        final JSONField methodAnno = getter.getAnnotation(JSONField.class);
        if (methodAnno != null) {
            if (!methodAnno.serialize()) {
                return null;
            }
            if (StringUtils.isNotEmpty(methodAnno.name())) {
                return methodAnno.name();
            }
        }
        final String legacyMethodName = resolveLegacyFastjsonFieldName(getter.getAnnotations());
        if (legacyMethodName != null) {
            return legacyMethodName.isEmpty() ? null : legacyMethodName;
        }
        final Field field = findField(objClass, propName);
        if (field != null) {
            final JSONField fieldAnno = field.getAnnotation(JSONField.class);
            if (fieldAnno != null) {
                if (!fieldAnno.serialize()) {
                    return null;
                }
                if (StringUtils.isNotEmpty(fieldAnno.name())) {
                    return fieldAnno.name();
                }
            }
            final String legacyFieldName = resolveLegacyFastjsonFieldName(field.getAnnotations());
            if (legacyFieldName != null) {
                return legacyFieldName.isEmpty() ? null : legacyFieldName;
            }
        }
        return propName;
    }

    /**
     * 零依赖兼容 POJO 上标注的 fastjson 1.x {@code com.alibaba.fastjson.annotation.JSONField}：
     * 返回 {@code null} 表示无有效覆写，返回空串表示 {@code serialize=false}，否则返回别名
     */
    private static String resolveLegacyFastjsonFieldName(final Annotation[] annotations) {
        for (final Annotation annotation : annotations) {
            if ("com.alibaba.fastjson.annotation.JSONField".equals(annotation.annotationType().getName())) {
                try {
                    final Object serialize = annotation.annotationType().getMethod("serialize").invoke(annotation);
                    if (Boolean.FALSE.equals(serialize)) {
                        return "";
                    }
                    final Object name = annotation.annotationType().getMethod("name").invoke(annotation);
                    if (name instanceof String && StringUtils.isNotEmpty((String) name)) {
                        return (String) name;
                    }
                } catch (ReflectiveOperationException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private static Field findField(final Class<?> objClass, final String propName) {
        for (final Field field : ReflectUtils.getFields(objClass)) {
            if (propName.equals(field.getName())) {
                return field;
            }
        }
        return null;
    }

    @Override
    public void setDateFormat(String format) {
        this.dateFormat = format;
    }

    @Override
    public String getDateFormat() {
        return this.dateFormat;
    }

    @Override
    public ForestDataType getDataType() {
        return ForestDataType.JSON;
    }
}
