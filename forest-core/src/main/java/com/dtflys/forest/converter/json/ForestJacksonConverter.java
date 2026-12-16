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

import com.dtflys.forest.converter.ConvertOptions;
import com.dtflys.forest.exceptions.ForestConvertException;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.Lazy;
import com.dtflys.forest.utils.ForestDataType;
import com.dtflys.forest.utils.NameUtils;
import com.dtflys.forest.utils.ReflectUtils;
import com.dtflys.forest.utils.StringUtils;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.ObjectCodec;
import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.Module;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategy;
import com.fasterxml.jackson.databind.SerializationConfig;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.cfg.MapperConfig;
import com.fasterxml.jackson.databind.introspect.AnnotatedField;
import com.fasterxml.jackson.databind.introspect.AnnotatedMember;
import com.fasterxml.jackson.databind.introspect.AnnotatedMethod;
import com.fasterxml.jackson.databind.introspect.BeanPropertyDefinition;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.DefaultSerializerProvider;
import com.fasterxml.jackson.databind.ser.SerializerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.MonthDay;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;


/**
 * 使用Jackson实现的消息转折实现类
 * @author Gongjun
 * @since 2016-06-04
 */
public class ForestJacksonConverter implements ForestJsonConverter {

    /** 日期格式 */
    private String dateFormat;

    protected ObjectMapper mapper;

    private final ThreadLocal<ForestRequest> requestThreadLocal = new InheritableThreadLocal<>();

    private final ThreadLocal<ConvertOptions> optionsThreadLocal = new InheritableThreadLocal<>();

    private static final String JSR310_MODULE_CLASS = "com.fasterxml.jackson.datatype.jsr310.JavaTimeModule";

    private static final Class<?>[] JAVA_TIME_STRING_TYPES = new Class<?>[]{
            LocalDateTime.class,
            LocalDate.class,
            LocalTime.class,
            YearMonth.class,
            OffsetDateTime.class,
            ZonedDateTime.class,
            Instant.class,
            OffsetTime.class,
            MonthDay.class,
            Year.class
    };

    public ForestJacksonConverter(final ObjectMapper mapper) {
        if (mapper != null) {
            // 外部传入的 ObjectMapper 完整保留用户的自定义模块与特性配置，仅补齐 Forest 内部 Lazy 序列化器
            this.mapper = mapper.copy();
            registerLazyModule(this.mapper);
        } else {
            this.mapper = createDefaultObjectMapper();
        }
    }

    public ForestJacksonConverter() {
        this.mapper = createDefaultObjectMapper();
    }

    private ObjectMapper createDefaultObjectMapper() {
        final ObjectMapper objectMapper = new ObjectMapper();
        registerLazyModule(objectMapper);
        registerJavaTimeModuleIfPresent(objectMapper);
        objectMapper.setSerializationInclusion(JsonInclude.Include.NON_NULL);
        objectMapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        objectMapper.configure(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, false);
        return objectMapper;
    }

    private void registerLazyModule(final ObjectMapper target) {
        final SimpleModule module = new SimpleModule();
        module.addSerializer(Lazy.class, new LazySerializer());
        target.registerModule(module);
    }

    /**
     * 在类路径存在 jackson-datatype-jsr310 时，自动为 Forest 默认 ObjectMapper 注册 JavaTimeModule，
     * 并仅对 java.time.* 类型应用字符串（ISO-8601）默认格式：
     * 既不全局关闭 WRITE_DATES_AS_TIMESTAMPS（100% 保留 v1.x java.util.Date 毫秒时间戳行为），
     * 也不覆盖字段级 @JsonFormat 注解。
     */
    private static void registerJavaTimeModuleIfPresent(final ObjectMapper target) {
        try {
            final Class<?> moduleClass = Class.forName(
                    JSR310_MODULE_CLASS, false, ForestJacksonConverter.class.getClassLoader());
            final Object instance = moduleClass.getDeclaredConstructor().newInstance();
            if (instance instanceof Module) {
                target.registerModule((Module) instance);
                final JsonFormat.Value stringShape = JsonFormat.Value.forShape(JsonFormat.Shape.STRING);
                for (final Class<?> timeType : JAVA_TIME_STRING_TYPES) {
                    target.configOverride(timeType).setFormat(stringShape);
                }
            }
        } catch (Throwable ignored) {
            // 未引入 jackson-datatype-jsr310 时静默降级，不阻断核心功能
        }
    }

    private class LazySerializer extends JsonSerializer<Lazy> {

        @Override
        public void serialize(Lazy lazy, JsonGenerator jsonGenerator, SerializerProvider serializerProvider) throws IOException {
            jsonGenerator.writeNull();
//            jsonGenerator.writeEndObject();
            /*ForestRequest request = (ForestRequest) serializerProvider.getAttribute("request");
            ConvertOptions options = (ConvertOptions) serializerProvider.getAttribute("options");
            if (!Lazy.isEvaluatingLazyValue(lazy, request)) {
                if (options != null) {
                    final Object evalValue = options.getValue(lazy, request);
                    if (!options.shouldIgnore(evalValue)) {
                        jsonGenerator.writeObject(evalValue);
                    }
                }
            }*/
        }
    }

    /**
     * 获取Jackson的Mapper对象
     * @return Jackson的Mapper对象，{@link ObjectMapper}类实例
     */
    public ObjectMapper getMapper() {
        return mapper;
    }

    @Override
    public String getDateFormat() {
        return dateFormat;
    }

    @Override
    public void setDateFormat(final String dateFormat) {
        this.dateFormat = dateFormat;
        if (StringUtils.isNotBlank(dateFormat)) {
            final DateFormat format = new SimpleDateFormat(dateFormat);
            getMapper().setDateFormat(format);
        }
    }

    @Override
    public <T> T convertToJavaObject(InputStream source, Class<T> targetType, Charset charset) {
        try {
            // 按调用方指定字符集解码输入流，兼容 GBK 等非 UTF-8 编码的 JSON 响应
            final Charset effectiveCharset = charset != null ? charset : StandardCharsets.UTF_8;
            return getMapper().readValue(new InputStreamReader(source, effectiveCharset), getMapper().getTypeFactory().constructType(targetType));
        } catch (IOException e) {
            throw new ForestConvertException(this, e);
        }
    }


    @Override
    public <T> T convertToJavaObject(InputStream source, Type targetType, Charset charset) {
        try {
            final Charset effectiveCharset = charset != null ? charset : StandardCharsets.UTF_8;
            return getMapper().readValue(new InputStreamReader(source, effectiveCharset), getMapper().getTypeFactory().constructType(targetType));
        } catch (IOException e) {
            throw new ForestConvertException(this, e);
        }
    }

    @Override
    public <T> T convertToJavaObject(final String source, final Type targetType) {
        try {
            return getMapper().readValue(source, getMapper().getTypeFactory().constructType(targetType));
        } catch (IOException e) {
            throw new ForestConvertException(this, e);
        }
    }

    @Override
    public <T> T convertToJavaObject(final byte[] source, final Class<T> targetType, final Charset charset) {
        try {
            final String str = StringUtils.fromBytes(source, charset);
            return getMapper().readValue(str, getMapper().getTypeFactory().constructType(targetType));
        } catch (IOException e) {
            throw new ForestConvertException(this, e);
        }
    }

    @Override
    public <T> T convertToJavaObject(final byte[] source, final Type targetType, final Charset charset) {
        try {
            final String str = StringUtils.fromBytes(source, charset);
            return getMapper().readValue(str, getMapper().getTypeFactory().constructType(targetType));
        } catch (IOException e) {
            throw new ForestConvertException(this, e);
        }
    }

    public <T> T convertToJavaObject(final String source, final Class<?> parametrized, Class<?> ...parameterClasses) {
        try {
            final JavaType javaType = getMapper().getTypeFactory().constructParametricType(parametrized, parameterClasses);
            return getMapper().readValue(source, javaType);
        } catch (IOException e) {
            throw new ForestConvertException(this, e);
        }
    }

    public <T> T convertToJavaObject(final String source, final JavaType javaType) {
        if (StringUtils.isBlank(source)) {
            return null;
        }
        try {
            return getMapper().readValue(source, javaType);
        } catch (IOException e) {
            throw new ForestConvertException(this, e);
        }
    }

    @Override
    public String encodeToString(final Object obj) {
        try {
            return getMapper().writeValueAsString(obj);
        } catch (Throwable e) {
            throw new ForestConvertException(this, e);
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
                Object val = objMap.get(key);
                if (Lazy.isEvaluatingLazyValue(val, request)) {
                    continue;
                }
                if (options != null) {
                    val = options.getValue(val, request);
                    if (options.shouldIgnore(val)) {
                        continue;
                    }
                }
                if (val != null) {
                    newMap.put(name, val);
                }
            }
            return newMap;
        }
        if (obj instanceof CharSequence) {
            return convertToJavaObject(obj.toString(), LinkedHashMap.class);
        }
        final ObjectMapper objectMapper = getMapper();
        final JavaType javaType = objectMapper.getTypeFactory().constructMapType(LinkedHashMap.class, String.class, Object.class);
        final Map<String, Object> map = objectMapper.convertValue(obj, javaType);
        final SerializationConfig serConfig = objectMapper.getSerializationConfig();
        final JsonInclude.Include valueInclusion = serConfig.getDefaultPropertyInclusion().getValueInclusion();
        final boolean excludeNullByMapper = valueInclusion == JsonInclude.Include.NON_NULL
                || valueInclusion == JsonInclude.Include.NON_EMPTY
                || valueInclusion == JsonInclude.Include.NON_ABSENT;
        // 复用 Jackson 自身属性内省结果（原生兼容 Java record、@JsonProperty 与 PropertyNamingStrategy），
        // 并严格以实际序列化产物 map 的键集合为写回边界，防止将被 @JsonIgnore/@JsonIgnoreProperties 忽略的属性重新写回
        final BeanDescription beanDesc = serConfig.introspect(objectMapper.constructType(obj.getClass()));
        final List<BeanPropertyDefinition> properties = beanDesc.findProperties();
        for (final BeanPropertyDefinition prop : properties) {
            final AnnotatedMember accessor = prop.getAccessor();
            if (accessor == null || !Lazy.class.isAssignableFrom(accessor.getRawType())) {
                continue;
            }
            final String jsonKey = prop.getName();
            if (!map.containsKey(jsonKey)) {
                continue;
            }
            if (options != null && options.shouldExclude(jsonKey)) {
                map.remove(jsonKey);
                continue;
            }
            final Object rawVal;
            try {
                accessor.fixAccess(true);
                rawVal = accessor.getValue(obj);
            } catch (IllegalArgumentException e) {
                throw new ForestRuntimeException(e);
            }
            if (rawVal instanceof Lazy) {
                if (Lazy.isEvaluatingLazyValue(rawVal, request)) {
                    map.remove(jsonKey);
                    continue;
                }
                Object evalVal = rawVal;
                if (options != null) {
                    evalVal = options.getValue(evalVal, request);
                    if (options.shouldIgnore(evalVal)) {
                        map.remove(jsonKey);
                        continue;
                    }
                }
                if (evalVal == null && excludeNullByMapper) {
                    map.remove(jsonKey);
                } else {
                    map.put(jsonKey, evalVal);
                }
            }
        }
        return map;
    }

    @Override
    public ForestDataType getDataType() {
        return ForestDataType.JSON;
    }

}