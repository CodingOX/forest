package com.dtflys.forest.utils;

import cn.hutool.core.map.MapUtil;
import com.dtflys.forest.annotation.AliasFor;
import com.dtflys.forest.annotation.BaseLifeCycle;
import com.dtflys.forest.annotation.MethodLifeCycle;
import com.dtflys.forest.annotation.OverrideAttribute;
import com.dtflys.forest.annotation.ParamLifeCycle;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.converter.json.ForestJsonConverter;
import com.dtflys.forest.converter.json.JSONConverterSelector;
import com.dtflys.forest.exceptions.ForestRuntimeException;

import java.lang.annotation.Annotation;
import java.lang.reflect.*;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class ReflectUtils {

    private static ForestJsonConverter FORM_MAP_CONVERTER;

    /**
     * 字段缓存
     */
    private static final Map<Class<?>, Field[]> FIELD_CACHE = new ConcurrentHashMap<>();

    /**
     * 方法缓存
     */
    private static final Map<Class<?>, Method[]> METHOD_CACHE = new ConcurrentHashMap<>();

    /**
     * JSON转换选择器
     * @since 1.5.0-BETA4
     */
    private static JSONConverterSelector jsonConverterSelector = new JSONConverterSelector();



    /**
     * 注解属性方法元数据缓存（基于 ClassValue 避免热部署场景 ClassLoader 泄漏）
     */
    private static final ClassValue<AnnotationMethodMeta[]> ANNOTATION_METHOD_CACHE = new ClassValue<AnnotationMethodMeta[]>() {
        @Override
        protected AnnotationMethodMeta[] computeValue(final Class<?> type) {
            if (!type.isAnnotation()) {
                return new AnnotationMethodMeta[0];
            }
            final Method[] declaredMethods = type.getDeclaredMethods();
            final Map<String, Method> methodByName = new LinkedHashMap<>(declaredMethods.length);
            final boolean nonPublicType = !Modifier.isPublic(type.getModifiers());
            for (final Method method : declaredMethods) {
                final String name = method.getName();
                if (excludedAnnotationMethodNames.contains(name)
                        || method.getParameterCount() > 0
                        || method.isSynthetic()
                        || method.isBridge()) {
                    continue;
                }
                if (nonPublicType) {
                    method.setAccessible(true);
                }
                methodByName.put(name, method);
            }
            final List<AnnotationMethodMeta> metas = new ArrayList<>(methodByName.size());
            for (final Method method : methodByName.values()) {
                final AliasFor aliasFor = method.getAnnotation(AliasFor.class);
                String aliasName = null;
                Method aliasMethod = null;
                if (aliasFor != null && StringUtils.isNotEmpty(aliasFor.value())) {
                    aliasName = aliasFor.value();
                    aliasMethod = methodByName.get(aliasName);
                }
                final OverrideAttribute overrideAttribute = method.getAnnotation(OverrideAttribute.class);
                boolean hasOverride = false;
                String overrideAttrName = null;
                if (overrideAttribute != null) {
                    hasOverride = true;
                    // 直接读取 @OverrideAttribute 成员，消除递归反射查找开销
                    String attrName = overrideAttribute.name();
                    if (StringUtils.isEmpty(attrName)) {
                        attrName = overrideAttribute.value();
                    }
                    overrideAttrName = StringUtils.isEmpty(attrName) ? method.getName() : attrName;
                }
                metas.add(new AnnotationMethodMeta(
                        method,
                        method.getName(),
                        aliasName,
                        aliasMethod,
                        hasOverride,
                        overrideAttrName,
                        method.getDefaultValue()));
            }
            return metas.toArray(new AnnotationMethodMeta[metas.size()]);
        }
    };

    /**
     * 目标类单参数 public setter 方法缓存（支持重载 setter，基于 ClassValue 防 ClassLoader 泄漏）
     */
    private static final ClassValue<Map<String, List<Method>>> SETTER_METHOD_CACHE = new ClassValue<Map<String, List<Method>>>() {
        @Override
        protected Map<String, List<Method>> computeValue(final Class<?> type) {
            final Method[] methods = type.getMethods();
            final Map<String, List<Method>> map = new HashMap<>();
            final boolean nonPublicType = !Modifier.isPublic(type.getModifiers());
            for (final Method method : methods) {
                if (Modifier.isStatic(method.getModifiers()) || method.getParameterCount() != 1) {
                    continue;
                }
                if (nonPublicType) {
                    method.setAccessible(true);
                }
                map.computeIfAbsent(method.getName(), k -> new ArrayList<>(2)).add(method);
            }
            return map.isEmpty() ? Collections.<String, List<Method>>emptyMap() : Collections.unmodifiableMap(map);
        }
    };

    private static final class AnnotationMethodMeta {
        final Method method;
        final String name;
        final String aliasName;
        final Method aliasMethod;
        final boolean hasOverrideAttribute;
        final String overrideAttrName;
        final Object defaultValue;

        AnnotationMethodMeta(final Method method,
                             final String name,
                             final String aliasName,
                             final Method aliasMethod,
                             final boolean hasOverrideAttribute,
                             final String overrideAttrName,
                             final Object defaultValue) {
            this.method = method;
            this.name = name;
            this.aliasName = aliasName;
            this.aliasMethod = aliasMethod;
            this.hasOverrideAttribute = hasOverrideAttribute;
            this.overrideAttrName = overrideAttrName;
            this.defaultValue = defaultValue;
        }
    }

    /**
     * 将 8 种基本类型映射为对应包装类，用于反射 setter 与注解属性赋值兼容性校验
     */
    private static Class<?> wrapPrimitive(final Class<?> type) {
        if (type == null || !type.isPrimitive()) {
            return type;
        }
        if (type == boolean.class) {
            return Boolean.class;
        }
        if (type == byte.class) {
            return Byte.class;
        }
        if (type == short.class) {
            return Short.class;
        }
        if (type == char.class) {
            return Character.class;
        }
        if (type == int.class) {
            return Integer.class;
        }
        if (type == long.class) {
            return Long.class;
        }
        if (type == float.class) {
            return Float.class;
        }
        if (type == double.class) {
            return Double.class;
        }
        return type;
    }

    private static boolean isValueCompatible(final Class<?> targetType, final Object value) {
        if (value == null) {
            return !targetType.isPrimitive();
        }
        final Class<?> wrappedTarget = wrapPrimitive(targetType);
        final Class<?> wrappedValue = wrapPrimitive(value.getClass());
        return wrappedTarget.isAssignableFrom(wrappedValue);
    }

    private static Object invokeAnnotationAttribute(final Annotation ann, final Method method) {
        try {
            return method.invoke(ann);
        } catch (InvocationTargetException | IllegalAccessException e) {
            throw new ForestRuntimeException(e);
        }
    }

    private static boolean isEmptyArray(final Object val) {
        return val != null && val.getClass().isArray() && Array.getLength(val) == 0;
    }

    private static Object cloneAnnotationValue(final Object val) {
        if (val == null || !val.getClass().isArray()) {
            return val;
        }
        if (val instanceof Object[]) {
            return ((Object[]) val).clone();
        }
        if (val instanceof int[]) {
            return ((int[]) val).clone();
        }
        if (val instanceof long[]) {
            return ((long[]) val).clone();
        }
        if (val instanceof boolean[]) {
            return ((boolean[]) val).clone();
        }
        if (val instanceof byte[]) {
            return ((byte[]) val).clone();
        }
        if (val instanceof short[]) {
            return ((short[]) val).clone();
        }
        if (val instanceof char[]) {
            return ((char[]) val).clone();
        }
        if (val instanceof float[]) {
            return ((float[]) val).clone();
        }
        if (val instanceof double[]) {
            return ((double[]) val).clone();
        }
        return val;
    }

    private static int annotationValueHashCode(final Object val) {
        if (val == null) {
            return 0;
        }
        if (val instanceof Object[]) {
            return Arrays.hashCode((Object[]) val);
        }
        if (val instanceof int[]) {
            return Arrays.hashCode((int[]) val);
        }
        if (val instanceof long[]) {
            return Arrays.hashCode((long[]) val);
        }
        if (val instanceof boolean[]) {
            return Arrays.hashCode((boolean[]) val);
        }
        if (val instanceof byte[]) {
            return Arrays.hashCode((byte[]) val);
        }
        if (val instanceof short[]) {
            return Arrays.hashCode((short[]) val);
        }
        if (val instanceof char[]) {
            return Arrays.hashCode((char[]) val);
        }
        if (val instanceof float[]) {
            return Arrays.hashCode((float[]) val);
        }
        if (val instanceof double[]) {
            return Arrays.hashCode((double[]) val);
        }
        return val.hashCode();
    }

    private static String annotationValueToString(final Object val) {
        if (val == null) {
            return "null";
        }
        if (val instanceof Object[]) {
            return Arrays.toString((Object[]) val);
        }
        if (val instanceof int[]) {
            return Arrays.toString((int[]) val);
        }
        if (val instanceof long[]) {
            return Arrays.toString((long[]) val);
        }
        if (val instanceof boolean[]) {
            return Arrays.toString((boolean[]) val);
        }
        if (val instanceof byte[]) {
            return Arrays.toString((byte[]) val);
        }
        if (val instanceof short[]) {
            return Arrays.toString((short[]) val);
        }
        if (val instanceof char[]) {
            return Arrays.toString((char[]) val);
        }
        if (val instanceof float[]) {
            return Arrays.toString((float[]) val);
        }
        if (val instanceof double[]) {
            return Arrays.toString((double[]) val);
        }
        return String.valueOf(val);
    }

    /**
     * 基于外层组合注解链（严格按「内 -> 外」顺序）的 {@link OverrideAttribute} 定义，
     * 为目标注解按需合成遵循 JDK {@link Annotation} 契约的动态代理。
     * <p>若无任何有效覆盖项则直接返回原 {@code target}，零代理开销。
     * <p>注意：受 Java 反射限制，若调用方显式传入的值同时等于外层属性默认值与目标属性默认值（或空哨兵值），
     * 反射无法与“未显式传参”区分，将按跳过覆盖处理以保留内层配置。
     *
     * @param target           待被覆盖的内层目标注解
     * @param outerAnnotations 外层组合注解链（顺序必须为：最靠近 target 的内层 -> 最外层）
     * @param <A>              目标注解类型
     * @return 应用属性覆盖后的注解实例（或原 {@code target}）
     */
    @SuppressWarnings("unchecked")
    public static <A extends Annotation> A synthesizeOverriddenAnnotation(final A target, final List<Annotation> outerAnnotations) {
        if (target == null || outerAnnotations == null || outerAnnotations.isEmpty()) {
            return target;
        }
        final Class<? extends Annotation> targetType = target.annotationType();
        final AnnotationMethodMeta[] targetMetas = ANNOTATION_METHOD_CACHE.get(targetType);
        if (targetMetas.length == 0) {
            return target;
        }
        final Map<String, AnnotationMethodMeta> targetMetaMap = new LinkedHashMap<>(targetMetas.length);
        for (final AnnotationMethodMeta meta : targetMetas) {
            targetMetaMap.put(meta.name, meta);
        }
        final Map<String, Object> overrides = new LinkedHashMap<>();
        for (final Annotation outerAnn : outerAnnotations) {
            if (outerAnn == null) {
                continue;
            }
            final AnnotationMethodMeta[] outerMetas = ANNOTATION_METHOD_CACHE.get(outerAnn.annotationType());
            if (outerMetas.length == 0) {
                continue;
            }
            final Map<String, Object> layerDirect = new LinkedHashMap<>();
            for (final AnnotationMethodMeta outerMeta : outerMetas) {
                if (!outerMeta.hasOverrideAttribute) {
                    continue;
                }
                final AnnotationMethodMeta targetMeta = targetMetaMap.get(outerMeta.overrideAttrName);
                if (targetMeta == null) {
                    continue;
                }
                Object val = invokeAnnotationAttribute(outerAnn, outerMeta.method);
                if ((val == null || (val instanceof CharSequence && StringUtils.isEmpty(String.valueOf(val))))
                        && outerMeta.aliasMethod != null) {
                    val = invokeAnnotationAttribute(outerAnn, outerMeta.aliasMethod);
                }
                if (val == null || (val instanceof CharSequence && StringUtils.isEmpty(String.valueOf(val)))) {
                    continue;
                }
                // 外层属性处于其自身默认值且为空哨兵或与目标默认值一致时，视为未显式传参，跳过以免抹掉内层配置
                if (Objects.deepEquals(val, outerMeta.defaultValue)
                        && (isEmptyArray(val) || Object.class.equals(val) || Objects.deepEquals(val, targetMeta.defaultValue))) {
                    continue;
                }
                if (!isValueCompatible(targetMeta.method.getReturnType(), val)) {
                    continue;
                }
                layerDirect.put(targetMeta.name, cloneAnnotationValue(val));
            }
            if (!layerDirect.isEmpty()) {
                // 先同步目标属性上互标的 @AliasFor 别名（例如 @Get 的 value <-> url），同层显式覆盖优先
                for (final Map.Entry<String, Object> entry : layerDirect.entrySet()) {
                    final AnnotationMethodMeta targetMeta = targetMetaMap.get(entry.getKey());
                    if (targetMeta != null && targetMeta.aliasName != null && !layerDirect.containsKey(targetMeta.aliasName)) {
                        final AnnotationMethodMeta aliasMeta = targetMetaMap.get(targetMeta.aliasName);
                        if (aliasMeta != null && isValueCompatible(aliasMeta.method.getReturnType(), entry.getValue())) {
                            overrides.put(aliasMeta.name, cloneAnnotationValue(entry.getValue()));
                        }
                    }
                }
                overrides.putAll(layerDirect);
            }
        }
        if (overrides.isEmpty()) {
            return target;
        }
        final Map<String, Object> effectiveValues = new LinkedHashMap<>(targetMetas.length);
        for (final AnnotationMethodMeta targetMeta : targetMetas) {
            if (overrides.containsKey(targetMeta.name)) {
                effectiveValues.put(targetMeta.name, overrides.get(targetMeta.name));
            } else {
                effectiveValues.put(targetMeta.name, cloneAnnotationValue(invokeAnnotationAttribute(target, targetMeta.method)));
            }
        }
        return (A) Proxy.newProxyInstance(
                targetType.getClassLoader(),
                new Class<?>[]{targetType},
                new OverriddenAnnotationInvocationHandler(targetType, targetMetas, effectiveValues));
    }

    /**
     * 完整遵循 {@link Annotation} 规范的合成注解代理处理器：
     * 基于有效属性计算 {@code equals}/{@code hashCode}/{@code toString}，并对返回数组执行防御性克隆。
     */
    private static final class OverriddenAnnotationInvocationHandler implements InvocationHandler {
        private final Class<? extends Annotation> annotationType;
        private final AnnotationMethodMeta[] metas;
        private final Map<String, Object> effectiveValues;

        OverriddenAnnotationInvocationHandler(final Class<? extends Annotation> annotationType,
                                              final AnnotationMethodMeta[] metas,
                                              final Map<String, Object> effectiveValues) {
            this.annotationType = annotationType;
            this.metas = metas;
            this.effectiveValues = effectiveValues;
        }

        @Override
        public Object invoke(final Object proxy, final Method method, final Object[] args) throws Throwable {
            final String name = method.getName();
            final int paramCount = method.getParameterCount();
            if (paramCount == 0) {
                if ("annotationType".equals(name)) {
                    return annotationType;
                }
                if ("hashCode".equals(name)) {
                    return computeHashCode();
                }
                if ("toString".equals(name)) {
                    return computeToString();
                }
                if (effectiveValues.containsKey(name)) {
                    return cloneAnnotationValue(effectiveValues.get(name));
                }
            } else if (paramCount == 1 && "equals".equals(name) && method.getParameterTypes()[0] == Object.class) {
                return computeEquals(proxy, args[0]);
            }
            throw new UnsupportedOperationException("Unsupported annotation method: " + method);
        }

        private boolean computeEquals(final Object proxy, final Object other) {
            if (proxy == other) {
                return true;
            }
            if (!annotationType.isInstance(other)) {
                return false;
            }
            final Annotation otherAnn = (Annotation) other;
            for (final AnnotationMethodMeta meta : metas) {
                final Object myVal = effectiveValues.get(meta.name);
                final Object otherVal = invokeAnnotationAttribute(otherAnn, meta.method);
                if (!Objects.deepEquals(myVal, otherVal)) {
                    return false;
                }
            }
            return true;
        }

        private int computeHashCode() {
            int result = 0;
            for (final AnnotationMethodMeta meta : metas) {
                final Object val = effectiveValues.get(meta.name);
                result += (127 * meta.name.hashCode()) ^ annotationValueHashCode(val);
            }
            return result;
        }

        private String computeToString() {
            final StringBuilder sb = new StringBuilder();
            sb.append('@').append(annotationType.getName()).append('(');
            for (int i = 0; i < metas.length; i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                final AnnotationMethodMeta meta = metas[i];
                sb.append(meta.name).append('=').append(annotationValueToString(effectiveValues.get(meta.name)));
            }
            sb.append(')');
            return sb.toString();
        }
    }

    /**
     * 被排除调注解方法名集合
     */
    private static Set<String> excludedAnnotationMethodNames = new HashSet<>();
    static {
        excludedAnnotationMethodNames.add("equals");
        excludedAnnotationMethodNames.add("getClass");
        excludedAnnotationMethodNames.add("annotationType");
        excludedAnnotationMethodNames.add("notify");
        excludedAnnotationMethodNames.add("notifyAll");
        excludedAnnotationMethodNames.add("wait");
        excludedAnnotationMethodNames.add("hashCode");
        excludedAnnotationMethodNames.add("toString");
        excludedAnnotationMethodNames.add("newProxyInstance");
        excludedAnnotationMethodNames.add("newProxyClass");
        excludedAnnotationMethodNames.add("getInvocationHandler");
    }
    
    
    public static boolean isAndroid() {
        try {
            Class.forName("android.os.Build");
            return true;
        } catch (ClassNotFoundException e) {
            String osName = System.getProperty("os.name", "").toLowerCase();
            return osName.startsWith("android");
        }
    }


    /**
     * 转换为 {@link Type} 接口实例
     *
     * @param type {@link Type}接口实例
     * @return  {@link Type} 接口实例
     */
    public static Type toType(final Type type) {
        if (type instanceof TypeReference) {
            return ((TypeReference<?>) type).getType();
        }
        return type;
    }

    /**
     * 转换为 {@link Class} 类型对象
     * <p>将抽象的 {@link Type} 接口实例转换为具体的 {@link Class} 类型对象实例
     *
     * @param genericType {@link Type}接口实例
     * @return  Java类，{@link Class}类实例
     */
    public static Class<?> toClass(final Type genericType) {
        if (genericType instanceof TypeReference) {
            return toClass(((TypeReference<?>) genericType).getType());
        }
        if (genericType instanceof ParameterizedType) {
            final ParameterizedType pt = (ParameterizedType) genericType;
            return ((Class<?>) pt.getRawType());
        } else if (genericType instanceof TypeVariable) {
            return (Class<?>) ((TypeVariable<?>) genericType).getBounds()[0];
        } else if (genericType instanceof WildcardType
                && "?".equals(genericType.toString())) {
            return Object.class;
        } else {
            try {
                return (Class<?>) genericType;
            } catch (Throwable th) {
                return Object.class;
            }
        }
    }

    /**
     * 转换为 {@link ParameterizedType} 类型对象
     * <p>将普通的 {@link Type} 类型对象转换为 {@link ParameterizedType} 类型对象
     * <p>通过 {@link ParameterizedType} 对象可以获取泛型的类型参数
     *
     * @param type 普通 Java Type 类型, {@link Type} 接口实例
     * @return 带泛型参数的 Type 类型, {@link ParameterizedType} 接口实例
     */
    public static ParameterizedType toParameterizedType(final Type type) {
        if (null == type) {
            return null;
        }
        if (type instanceof ParameterizedType) {
            return  (ParameterizedType) type;
        } else if (type instanceof Class) {
            final Class<?> clazz = (Class<?>) type;
            Type genericSuper = clazz.getGenericSuperclass();
            if (genericSuper == null || Object.class.equals(genericSuper)) {
                final Type[] genericInterfaces = clazz.getGenericInterfaces();
                if (genericInterfaces.length > 0) {
                    genericSuper = genericInterfaces[0];
                }
            }
            return toParameterizedType(genericSuper);
        }
        return null;
    }

    /**
     * 获取所有泛型参数类型
     * <p>从一个带泛型的类型中获取其所有的泛型参数类型
     *
     * @param type {@link Type} 接口实例
     * @return 多个泛型参数类型, {@link Type} 接口数组
     */
    public static Type[] getGenericTypeArguments(final Type type) {
        final ParameterizedType pType = toParameterizedType(type);
        if (pType != null) {
            return pType.getActualTypeArguments();
        }
        return null;
    }

    /**
     * 根据下标获取单个泛型参数类型
     * <p>从一个带泛型的类型中获取其第 index 个泛型参数类型
     *
     * @param type {@link Type} 接口实例
     * @param index 泛型参数类型下标, 表示第几个泛型参数, 从0开始记
     * @return 泛型参数类型, {@link Type} 接口实例
     */
    public static Type getGenericArgument(final Type type, final int index) {
        final Type[] arguments = getGenericTypeArguments(type);
        if (arguments != null && arguments.length > index) {
            return arguments[index];
        }
        return null;
    }

    /**
     * 获取第一个泛型参数类型
     * <p>从一个带泛型的类型中获取其第一个泛型参数类型
     *
     * @param type {@link Type} 接口实例
     * @return 泛型参数类型, {@link Type} 接口实例
     */
    public static Type getGenericArgument(final Type type) {
        return getGenericArgument(type, 0);
    }

    /**
     * 是否是Java基本类型
     *
     * @param type Java类，{@link Class}类实例
     * @return {@code true}：是基本类型，{@code false}：不是基本类型
     */
    public static boolean isPrimaryType(final Class<?> type) {
        if (byte.class.isAssignableFrom(type) || Byte.class.isAssignableFrom(type)) {
            return true;
        }
        if (boolean.class.isAssignableFrom(type) || Boolean.class.isAssignableFrom(type)) {
            return true;
        }
        if (int.class.isAssignableFrom(type) || Integer.class.isAssignableFrom(type)) {
            return true;
        }
        if (long.class.isAssignableFrom(type) || Long.class.isAssignableFrom(type)) {
            return true;
        }
        if (short.class.isAssignableFrom(type) || Short.class.isAssignableFrom(type)) {
            return true;
        }
        if (float.class.isAssignableFrom(type) || Float.class.isAssignableFrom(type)) {
            return true;
        }
        if (double.class.isAssignableFrom(type) || Double.class.isAssignableFrom(type)) {
            return true;
        }
        if (char.class.isAssignableFrom(type) || Character.class.isAssignableFrom(type)) {
            return true;
        }
        if (BigDecimal.class.isAssignableFrom(type)) {
            return true;
        }
        if (BigInteger.class.isAssignableFrom(type)) {
            return true;
        }
        if (CharSequence.class.isAssignableFrom(type)) {
            return true;
        }
        return false;
    }

    
    public static boolean  isAssignableFrom(final Class<?> type1, final Class<?> type2) {
        if (type1.isAssignableFrom(type2)) {
            return true;
        }
        if (isPrimaryType(type1) && isPrimaryType(type2)) {
            if (byte.class.isAssignableFrom(type1) && Byte.class.isAssignableFrom(type2)) {
                return true;
            }
            if (int.class.isAssignableFrom(type1) && Integer.class.isAssignableFrom(type2)) {
                return true;
            }
            if (long.class.isAssignableFrom(type1) && Long.class.isAssignableFrom(type2)) {
                return true;
            }
            if (short.class.isAssignableFrom(type1) && Short.class.isAssignableFrom(type2)) {
                return true;
            }
            if (float.class.isAssignableFrom(type1) && Float.class.isAssignableFrom(type2)) {
                return true;
            }
            if (double.class.isAssignableFrom(type1) && Double.class.isAssignableFrom(type2)) {
                return true;
            }
            if (char.class.isAssignableFrom(type1) && Character.class.isAssignableFrom(type2)) {
                return true;
            }
            if (boolean.class.isAssignableFrom(type1) && Boolean.class.isAssignableFrom(type2)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 是否为基本数组类型
     * @param type Java类，{@link Class}类实例
     * @return {@code true}：是基本数组类型，{@code false}：不是基本数组类型
     */
    public static boolean isPrimaryArrayType(final Class<?> type) {
        if (!type.isArray()) {
            return false;
        }
        if (byte[].class.isAssignableFrom(type) || Byte[].class.isAssignableFrom(type)) {
            return true;
        }
        if (boolean[].class.isAssignableFrom(type) || Boolean[].class.isAssignableFrom(type)) {
            return true;
        }
        if (int[].class.isAssignableFrom(type) || Integer[].class.isAssignableFrom(type)) {
            return true;
        }
        if (long[].class.isAssignableFrom(type) || Long[].class.isAssignableFrom(type)) {
            return true;
        }
        if (short[].class.isAssignableFrom(type) || Short[].class.isAssignableFrom(type)) {
            return true;
        }
        if (float[].class.isAssignableFrom(type) || Float[].class.isAssignableFrom(type)) {
            return true;
        }
        if (double[].class.isAssignableFrom(type) || Double[].class.isAssignableFrom(type)) {
            return true;
        }
        if (BigDecimal[].class.isAssignableFrom(type)) {
            return true;
        }
        if (BigInteger[].class.isAssignableFrom(type)) {
            return true;
        }
        if (CharSequence[].class.isAssignableFrom(type)) {
            return true;
        }
        return false;
    }


    public static Map<String, Object> getAttributesFromAnnotation(final Annotation ann) {
        return getAttributesFromAnnotation(ann, false);
    }

    /**
     * 从注解对象中获取所有属性
     * @param ann 注解对象，{@link Annotation}接口实例
     * @param checkOverrideAttribute 是否检测属性重写
     * @return 注解对象中有属性 {@link Map}表对象，Key：属性名 Value：属性值
     */
    public static Map<String, Object> getAttributesFromAnnotation(final Annotation ann, final boolean checkOverrideAttribute) {
        final Map<String, Object> results = new HashMap<>();
        if (ann == null) {
            return results;
        }
        final AnnotationMethodMeta[] metas = ANNOTATION_METHOD_CACHE.get(ann.annotationType());
        for (final AnnotationMethodMeta meta : metas) {
            if (checkOverrideAttribute && !meta.hasOverrideAttribute) {
                continue;
            }
            // 直接调用已缓存的 Method，避免每次循环重新 clazz.getMethod(name) 及递归反射解析 @OverrideAttribute
            final Object ret = invokeAnnotationAttribute(ann, meta.method);
            final boolean retEmpty = ret == null || (ret instanceof CharSequence && StringUtils.isEmpty(String.valueOf(ret)));
            final Object value = retEmpty
                    ? (meta.aliasMethod != null ? invokeAnnotationAttribute(ann, meta.aliasMethod) : null)
                    : ret;
            if (value != null) {
                if (checkOverrideAttribute) {
                    if (value instanceof CharSequence && StringUtils.isEmpty(String.valueOf(value))) {
                        continue;
                    }
                    results.put(meta.overrideAttrName, value);
                } else {
                    results.put(meta.name, value);
                }
            }
        }
        return results;
    }

    /**
     * 判断是否为Forest注解
     *
     * @param annotation 注解对象
     * @return {@code true}: 是Forest注解；{@code false}: 不是Forest注解
     */
    public static boolean isForestAnnotation(final Annotation annotation) {
        return annotation != null && isForestAnnotation(annotation.annotationType());
    }

    /**
     * 判断是否为Forest注解
     *
     * @param annotationType 注解类
     * @return {@code true}: 是Forest注解；{@code false}: 不是Forest注解
     */
    public static boolean isForestAnnotation(final Class<?> annotationType) {
        return isForestBaseAnnotation(annotationType)
                || isForestMethodAnnotation(annotationType)
                || isForestParamAnnotation(annotationType);
    }


    /**
     * 判断是否为Forest接口注解
     *
     * @param annotationType 注解类
     * @return {@code true}: 是Forest接口注解；{@code false}: 不是Forest接口注解
     */
    public static boolean isForestBaseAnnotation(final Class<?> annotationType) {
        final Annotation mlcAnn = annotationType.getAnnotation(BaseLifeCycle.class);
        return mlcAnn != null;
    }


    /**
     * 判断是否为Forest方法注解
     *
     * @param annotation 注解对象
     * @return {@code true}: 是Forest方法注解；{@code false}: 不是Forest方法注解
     */
    public static boolean isForestMethodAnnotation(final Annotation annotation) {
        return isForestMethodAnnotation(annotation.annotationType());
    }

    /**
     * 判断是否为Forest方法注解
     *
     * @param annotationType 注解类
     * @return {@code true}: 是Forest方法注解；{@code false}: 不是Forest方法注解
     */
    public static boolean isForestMethodAnnotation(final Class<?> annotationType) {
        final Annotation mlcAnn = annotationType.getAnnotation(MethodLifeCycle.class);
        return mlcAnn != null;
    }


    /**
     * 判断是否为Forest注解
     *
     * @param annotation 注解对象
     * @return {@code true}: 是Forest参数注解；{@code false}: 不是Forest参数注解
     */
    public static boolean isForestParamAnnotation(final Annotation annotation) {
        return isForestParamAnnotation(annotation.annotationType());
    }

    /**
     * 判断是否为Forest参数注解
     *
     * @param annotationType 注解类
     * @return {@code true}: 是Forest参数注解；{@code false}: 不是Forest参数注解
     */
    public static boolean isForestParamAnnotation(final Class<?> annotationType) {
        final Annotation mlcAnn = annotationType.getAnnotation(ParamLifeCycle.class);
        return mlcAnn != null;
    }

    public static boolean canAnnotationUseForInterface(final Class<?> annotationType) {
        return isForestBaseAnnotation(annotationType);
    }

    public static boolean canAnnotationUseForMethod(final Class<?> annotationType) {
        return isForestMethodAnnotation(annotationType);
    }

    public static boolean canAnnotationUseForParam(final Class<?> annotationType) {
        return isForestParamAnnotation(annotationType);
    }

    /**
     * 调用注解方法
     *
     * @param ann 注解对象
     * @param clazz 注解类
     * @param name 方法名
     * @param args 方法调用参数
     * @return 方法调用返回值
     */
    private static Object invokeAnnotationMethod(final Annotation ann, final Class<?> clazz, final String name, final Object[] args) {
        try {
            final Method method = clazz.getMethod(name);
            return method.invoke(ann, args);
        } catch (NoSuchMethodException | InvocationTargetException | IllegalAccessException e) {
            throw new ForestRuntimeException(e);
        }
    }


    public static void copyAnnotationAttributes(Annotation source, Object target) {
        if (source == null || target == null) {
            return;
        }
        final Map<String, Object> attrs = getAttributesFromAnnotation(source);
        final Map<String, List<Method>> setterMap = SETTER_METHOD_CACHE.get(target.getClass());
        for (final Map.Entry<String, Object> entry : attrs.entrySet()) {
            final String methodName = NameUtils.setterName(entry.getKey());
            final List<Method> candidates = setterMap.get(methodName);
            if (candidates == null || candidates.isEmpty()) {
                continue;
            }
            final Object value = entry.getValue();
            Method setterMethod = null;
            // 支持重载 setter（如 MetaRequest.setBodyType(String/ForestDataType)）及 8 种基本类型装箱匹配
            for (final Method candidate : candidates) {
                if (isValueCompatible(candidate.getParameterTypes()[0], value)) {
                    setterMethod = candidate;
                    break;
                }
            }
            if (setterMethod == null && value == null) {
                setterMethod = candidates.get(0);
            }
            if (setterMethod != null) {
                try {
                    setterMethod.invoke(target, value);
                } catch (Throwable e) {
                    throw new ForestRuntimeException(e);
                }
            }
        }
    }


    public static Map convertObjectToMap(Object srcObj, ForestConfiguration configuration) {
        if (configuration != null) {
            return configuration.getJsonConverter().convertObjectToMap(srcObj);
        }
        if (FORM_MAP_CONVERTER == null) {
            FORM_MAP_CONVERTER = jsonConverterSelector.select();
        }
        return FORM_MAP_CONVERTER.convertObjectToMap(srcObj);
    }

    /**
     * 获取类中所有的字段 (包括所有父类的)
     *
     * @param clazz 类
     * @return 字段列表
     * @since 1.5.30
     */
    public static Field[] getFields(final Class<?> clazz) {
        Validations.assertParamNotNull(clazz, "clazz");
        return FIELD_CACHE.computeIfAbsent(clazz, key -> getFieldsWithoutCache(key, true));
    }

    private static Field[] getFieldsWithoutCache(final Class<?> clazz, final boolean withSuperClassFields) {
        final List<Field> allFields = new LinkedList<>();
        Class<?> thisClass = clazz;
        while (thisClass != null && thisClass != Object.class) {
            final Field[] declaredFields = thisClass.getDeclaredFields();
            for (Field declaredField : declaredFields) {
                allFields.add(declaredField);
            }
            thisClass = withSuperClassFields ? thisClass.getSuperclass() : null;
        }
        return allFields.toArray(new Field[allFields.size()]);
    }


    /**
     * 获取类中所有的方法 (包括所有父类的)
     *
     * @param clazz 类
     * @return 方法列表
     */
    public static Method[] getMethods(final Class<?> clazz) {
        Validations.assertParamNotNull(clazz, "clazz");
        return METHOD_CACHE.computeIfAbsent(clazz, key -> getMethodsWithoutCache(key, true));
    }


    private static Method[] getMethodsWithoutCache(final Class<?> clazz, final boolean withSuperClassMethods) {
        final List<Method> allMethods = new LinkedList<>();
        Class<?> thisClass = clazz;
        while (thisClass != null && thisClass != Object.class) {
            final Method[] declaredMethods = thisClass.getDeclaredMethods();
            for (final Method declaredMethod : declaredMethods) {
                allMethods.add(declaredMethod);
            }
            thisClass = withSuperClassMethods ? thisClass.getSuperclass() : null;
        }

        return allMethods.toArray(new Method[allMethods.size()]);
    }


}
