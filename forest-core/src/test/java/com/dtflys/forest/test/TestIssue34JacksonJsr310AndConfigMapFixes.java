package com.dtflys.forest.test;

import com.dtflys.forest.Forest;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.converter.ConvertOptions;
import com.dtflys.forest.converter.ForestConverter;
import com.dtflys.forest.converter.json.ForestJacksonConverter;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.Lazy;
import com.dtflys.forest.utils.ForestDataType;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import org.junit.Test;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #34 核心模块回归测试：
 * 1. ForestJacksonConverter 默认构造自动注册 JSR310（JavaTimeModule）并以 ISO-8601 字符串输出 java.time.*，
 *    同时保持字段级 @JsonFormat 优先级及 java.util.Date 毫秒时间戳兼容性；
 * 2. ForestJacksonConverter(ObjectMapper) 外部构造保留用户自定义模块且补齐 LazySerializer；
 * 3. 无 jackson-datatype-jsr310 依赖的类加载器隔离环境下静默降级不抛异常；
 * 4. ForestConfiguration NullSafeConverterMap 对 null key/value 及外部 HashMap 包装安全不抛 NPE。
 */
public class TestIssue34JacksonJsr310AndConfigMapFixes {

    public static class JavaTimeDto {
        private LocalDateTime dateTime;
        private LocalDate date;
        private LocalTime time;
        private YearMonth yearMonth;
        private Instant instant;
        @JsonFormat(pattern = "yyyy/MM/dd HH:mm:ss")
        private LocalDateTime customFormatted;
        private Date legacyDate;

        public LocalDateTime getDateTime() {
            return dateTime;
        }

        public void setDateTime(LocalDateTime dateTime) {
            this.dateTime = dateTime;
        }

        public LocalDate getDate() {
            return date;
        }

        public void setDate(LocalDate date) {
            this.date = date;
        }

        public LocalTime getTime() {
            return time;
        }

        public void setTime(LocalTime time) {
            this.time = time;
        }

        public YearMonth getYearMonth() {
            return yearMonth;
        }

        public void setYearMonth(YearMonth yearMonth) {
            this.yearMonth = yearMonth;
        }

        public Instant getInstant() {
            return instant;
        }

        public void setInstant(Instant instant) {
            this.instant = instant;
        }

        public LocalDateTime getCustomFormatted() {
            return customFormatted;
        }

        public void setCustomFormatted(LocalDateTime customFormatted) {
            this.customFormatted = customFormatted;
        }

        public Date getLegacyDate() {
            return legacyDate;
        }

        public void setLegacyDate(Date legacyDate) {
            this.legacyDate = legacyDate;
        }
    }

    public static class ExternalMapperLazyDto {
        private final LocalDateTime ts;
        private final Lazy<String> token;

        public ExternalMapperLazyDto(LocalDateTime ts, Lazy<String> token) {
            this.ts = ts;
            this.token = token;
        }

        public LocalDateTime getTs() {
            return ts;
        }

        public Lazy<String> getToken() {
            return token;
        }
    }

    @Test
    public void testDefaultJacksonConverterSupportsJsr310WithoutBreakingLegacyDateOrJsonFormat() {
        ForestJacksonConverter converter = new ForestJacksonConverter();
        // 确认未全局关闭 WRITE_DATES_AS_TIMESTAMPS，保持 java.util.Date 毫秒时间戳行为
        assertThat(converter.getMapper().isEnabled(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)).isTrue();

        Date legacy = new Date(1700000000000L);
        JavaTimeDto dto = new JavaTimeDto();
        dto.setDateTime(LocalDateTime.of(2026, 4, 15, 9, 30, 45));
        dto.setDate(LocalDate.of(2026, 4, 15));
        dto.setTime(LocalTime.of(9, 30, 45));
        dto.setYearMonth(YearMonth.of(2026, 4));
        dto.setInstant(Instant.parse("2026-04-15T01:30:45Z"));
        dto.setCustomFormatted(LocalDateTime.of(2026, 4, 15, 9, 30, 45));
        dto.setLegacyDate(legacy);

        String json = converter.encodeToString(dto);
        assertThat(json).contains("\"dateTime\":\"2026-04-15T09:30:45\"");
        assertThat(json).contains("\"date\":\"2026-04-15\"");
        assertThat(json).contains("\"time\":\"09:30:45\"");
        assertThat(json).contains("\"yearMonth\":\"2026-04\"");
        assertThat(json).contains("\"instant\":\"2026-04-15T01:30:45Z\"");
        // 字段级 @JsonFormat 优先于 configOverride
        assertThat(json).contains("\"customFormatted\":\"2026/04/15 09:30:45\"");
        // java.util.Date 仍保持数字时间戳
        assertThat(json).contains("\"legacyDate\":1700000000000");

        // 往返反序列化完整还原
        JavaTimeDto decoded = converter.convertToJavaObject(json, JavaTimeDto.class);
        assertThat(decoded.getDateTime()).isEqualTo(dto.getDateTime());
        assertThat(decoded.getDate()).isEqualTo(dto.getDate());
        assertThat(decoded.getTime()).isEqualTo(dto.getTime());
        assertThat(decoded.getYearMonth()).isEqualTo(dto.getYearMonth());
        assertThat(decoded.getInstant()).isEqualTo(dto.getInstant());
        assertThat(decoded.getCustomFormatted()).isEqualTo(dto.getCustomFormatted());
        assertThat(decoded.getLegacyDate()).isEqualTo(legacy);
    }

    @Test
    public void testExternalObjectMapperPreservesCustomJsr310SerializerAndSupportsLazy() {
        ObjectMapper externalMapper = new ObjectMapper();
        SimpleModule customModule = new SimpleModule();
        customModule.addSerializer(LocalDateTime.class, new JsonSerializer<LocalDateTime>() {
            @Override
            public void serialize(LocalDateTime value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
                gen.writeString("CUSTOM_LDT:" + value.getYear());
            }
        });
        externalMapper.registerModule(customModule);

        ForestJacksonConverter converter = new ForestJacksonConverter(externalMapper);
        ExternalMapperLazyDto dto = new ExternalMapperLazyDto(
                LocalDateTime.of(2026, 4, 15, 10, 0),
                req -> "lazy-ok"
        );
        // 1) 保留外部自定义 LocalDateTime 序列化器，不被 Forest 的 JavaTimeModule 覆盖
        String json = converter.encodeToString(dto);
        assertThat(json).contains("\"ts\":\"CUSTOM_LDT:2026\"");

        // 2) 拷贝构造同步补齐了 LazySerializer，Lazy 字段可正常求值展开
        ForestRequest<?> req = Forest.post("http://127.0.0.1/ext-lazy");
        Map<String, Object> map = converter.convertObjectToMap(dto, req, ConvertOptions.defaultOptions());
        assertThat(map).containsEntry("ts", "CUSTOM_LDT:2026");
        assertThat(map).containsEntry("token", "lazy-ok");
    }

    @Test
    public void testDefaultJacksonConverterDegradesGracefullyWithoutJsr310OnClasspath() throws Exception {
        URL coreClassesUrl = ForestJacksonConverter.class.getProtectionDomain().getCodeSource().getLocation();
        final ClassLoader parent = ForestJacksonConverter.class.getClassLoader();
        try (URLClassLoader hidingLoader = new URLClassLoader(new URL[]{coreClassesUrl}, parent) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if ("com.fasterxml.jackson.datatype.jsr310.JavaTimeModule".equals(name)) {
                    throw new ClassNotFoundException("Hidden by test classloader: " + name);
                }
                if ("com.dtflys.forest.converter.json.ForestJacksonConverter".equals(name)
                        || name.startsWith("com.dtflys.forest.converter.json.ForestJacksonConverter$")) {
                    synchronized (getClassLoadingLock(name)) {
                        Class<?> c = findLoadedClass(name);
                        if (c == null) {
                            c = findClass(name);
                        }
                        if (resolve) {
                            resolveClass(c);
                        }
                        return c;
                    }
                }
                return super.loadClass(name, resolve);
            }
        }) {
            Class<?> isolatedClass = hidingLoader.loadClass("com.dtflys.forest.converter.json.ForestJacksonConverter");
            assertThat(isolatedClass.getClassLoader()).isSameAs(hidingLoader);

            Object isolatedConverter = isolatedClass.getDeclaredConstructor().newInstance();
            Object mapper = isolatedClass.getMethod("getMapper").invoke(isolatedConverter);
            assertThat(mapper).isNotNull();

            Map<String, Object> sample = new HashMap<>();
            sample.put("k", "v");
            Object encoded = isolatedClass.getMethod("encodeToString", Object.class).invoke(isolatedConverter, sample);
            assertThat(encoded).isEqualTo("{\"k\":\"v\"}");
        }
    }

    @Test
    public void testForestConfigurationConverterMapIsNullSafe() {
        ForestConfiguration cfg = ForestConfiguration.createConfiguration();

        // 1) get(null) 不抛 NPE
        assertThat(cfg.getConverterMap().get(null)).isNull();
        assertThat(cfg.getConverterMap().containsKey(null)).isFalse();
        assertThat(cfg.getConverterMap().containsValue(null)).isFalse();

        // 2) setJsonConverter(null) / setXmlConverter(null) 安全移除条目，不抛 NPE
        cfg.setJsonConverter(null);
        cfg.setXmlConverter(null);
        assertThat(cfg.getConverterMap().containsKey(ForestDataType.JSON)).isFalse();
        assertThat(cfg.getConverterMap().containsKey(ForestDataType.XML)).isFalse();

        // 3) 清除后读取抛出清晰的业务异常（而非 ConcurrentHashMap NPE），重新设置后即可恢复
        assertThatThrownBy(cfg::getJsonConverter)
                .isInstanceOf(ForestRuntimeException.class)
                .hasMessageContaining("JSON converter cannot be found");
        ForestJacksonConverter restored = new ForestJacksonConverter();
        cfg.setJsonConverter(restored);
        assertThat(cfg.getJsonConverter()).isSameAs(restored);

        // 4) setConverterMap 传入含 null key / null value 的外部 HashMap 时自动过滤并安全包装
        Map<ForestDataType, ForestConverter> raw = new HashMap<>();
        raw.put(null, new ForestJacksonConverter());
        raw.put(ForestDataType.JSON, null);
        ForestJacksonConverter jackson = new ForestJacksonConverter();
        raw.put(ForestDataType.TEXT, jackson);
        cfg.setConverterMap(raw);

        assertThat(cfg.getConverterMap().get(null)).isNull();
        assertThat(cfg.getConverterMap().get(ForestDataType.JSON)).isNull();
        assertThat(cfg.getConverterMap().get(ForestDataType.TEXT)).isSameAs(jackson);
    }
}
