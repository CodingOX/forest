package com.dtflys.forest.utils;

import com.dtflys.forest.exceptions.ForestRuntimeException;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * JDK 8 编译兼容的 Java Record（JDK 16+）反射工具类。
 * <p>在 JDK 8–15 环境下零开销返回 {@code false}/空列表；在 JDK 16+ 环境下通过 {@link ClassValue}
 * 缓存不可变组件元数据，避免类卸载泄漏与重复反射开销。</p>
 */
public final class RecordUtils {

    private static final Method CLASS_IS_RECORD;
    private static final Method CLASS_GET_RECORD_COMPONENTS;
    private static final Method COMPONENT_GET_NAME;
    private static final Method COMPONENT_GET_ACCESSOR;
    private static final Method COMPONENT_GET_GENERIC_TYPE;
    private static final Method COMPONENT_GET_ANNOTATIONS;

    static {
        Method isRecord = null;
        Method getRecordComponents = null;
        Method getName = null;
        Method getAccessor = null;
        Method getGenericType = null;
        Method getAnnotations = null;
        try {
            isRecord = Class.class.getMethod("isRecord");
            getRecordComponents = Class.class.getMethod("getRecordComponents");
            final Class<?> rcClass = Class.forName("java.lang.reflect.RecordComponent");
            getName = rcClass.getMethod("getName");
            getAccessor = rcClass.getMethod("getAccessor");
            getGenericType = rcClass.getMethod("getGenericType");
            getAnnotations = rcClass.getMethod("getAnnotations");
        } catch (Throwable ignored) {
            // JDK 8–15 无 java.lang.reflect.RecordComponent，保持全部为 null 即可平滑降级
            isRecord = null;
            getRecordComponents = null;
            getName = null;
            getAccessor = null;
            getGenericType = null;
            getAnnotations = null;
        }
        CLASS_IS_RECORD = isRecord;
        CLASS_GET_RECORD_COMPONENTS = getRecordComponents;
        COMPONENT_GET_NAME = getName;
        COMPONENT_GET_ACCESSOR = getAccessor;
        COMPONENT_GET_GENERIC_TYPE = getGenericType;
        COMPONENT_GET_ANNOTATIONS = getAnnotations;
    }

    private static final ClassValue<List<RecordComponentMeta>> COMPONENT_CACHE = new ClassValue<List<RecordComponentMeta>>() {
        @Override
        protected List<RecordComponentMeta> computeValue(Class<?> type) {
            if (!isRecord(type)) {
                return Collections.emptyList();
            }
            try {
                final Object[] components = (Object[]) CLASS_GET_RECORD_COMPONENTS.invoke(type);
                if (components == null || components.length == 0) {
                    return Collections.emptyList();
                }
                final List<RecordComponentMeta> result = new ArrayList<>(components.length);
                final boolean classPublic = Modifier.isPublic(type.getModifiers());
                for (final Object component : components) {
                    final String name = (String) COMPONENT_GET_NAME.invoke(component);
                    final Method accessor = (Method) COMPONENT_GET_ACCESSOR.invoke(component);
                    final Type genericType = (Type) COMPONENT_GET_GENERIC_TYPE.invoke(component);
                    final Annotation[] compAnnos = (Annotation[]) COMPONENT_GET_ANNOTATIONS.invoke(component);
                    if (accessor != null && (!classPublic || !Modifier.isPublic(accessor.getModifiers()))) {
                        try {
                            accessor.setAccessible(true);
                        } catch (Throwable ignored) {
                            // 兼容 JDK 16+ 强封装 InaccessibleObjectException，继续保留原访问器尝试调用
                        }
                    }
                    Field backingField = null;
                    try {
                        backingField = type.getDeclaredField(name);
                    } catch (NoSuchFieldException ignored) {
                    }
                    result.add(new RecordComponentMeta(
                            name,
                            accessor,
                            genericType != null ? genericType : (accessor != null ? accessor.getGenericReturnType() : Object.class),
                            backingField,
                            compAnnos != null ? compAnnos : new Annotation[0]
                    ));
                }
                return Collections.unmodifiableList(result);
            } catch (Throwable e) {
                throw new ForestRuntimeException("[Forest] Failed to introspect record components for " + type.getName(), e);
            }
        }
    };

    private RecordUtils() {
    }

    /**
     * 判断给定类型是否为 Java record（JDK 8–15 恒返回 {@code false}）
     */
    public static boolean isRecord(final Class<?> clazz) {
        if (clazz == null || CLASS_IS_RECORD == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(CLASS_IS_RECORD.invoke(clazz));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 获取给定 record 类的不可变组件元数据列表（按声明顺序）
     */
    public static List<RecordComponentMeta> getRecordComponents(final Class<?> clazz) {
        if (clazz == null || CLASS_IS_RECORD == null) {
            return Collections.emptyList();
        }
        return COMPONENT_CACHE.get(clazz);
    }

    /**
     * 不可变的 Java Record 组件元数据
     */
    public static final class RecordComponentMeta {
        private final String name;
        private final Method accessor;
        private final Type genericType;
        private final Field backingField;
        private final Annotation[] componentAnnotations;

        RecordComponentMeta(String name,
                            Method accessor,
                            Type genericType,
                            Field backingField,
                            Annotation[] componentAnnotations) {
            this.name = name;
            this.accessor = accessor;
            this.genericType = genericType;
            this.backingField = backingField;
            this.componentAnnotations = componentAnnotations;
        }

        public String getName() {
            return name;
        }

        public Method getAccessor() {
            return accessor;
        }

        public Type getGenericType() {
            return genericType;
        }

        public Field getBackingField() {
            return backingField;
        }

        public Annotation[] getComponentAnnotations() {
            return componentAnnotations;
        }

        /**
         * 依次从组件声明、访问器方法、底层字段查找指定注解
         */
        public <A extends Annotation> A findAnnotation(Class<A> annotationType) {
            for (Annotation anno : componentAnnotations) {
                if (annotationType.isInstance(anno)) {
                    return annotationType.cast(anno);
                }
            }
            if (accessor != null) {
                final A methodAnno = accessor.getAnnotation(annotationType);
                if (methodAnno != null) {
                    return methodAnno;
                }
            }
            if (backingField != null) {
                return backingField.getAnnotation(annotationType);
            }
            return null;
        }

        /**
         * 通过组件访问器读取 record 实例上的组件值
         */
        public Object getValue(Object recordInstance) {
            if (accessor == null) {
                return null;
            }
            try {
                return accessor.invoke(recordInstance);
            } catch (IllegalAccessException | InvocationTargetException e) {
                throw new ForestRuntimeException(
                        "[Forest] Failed to read record component '" + name + "' on " + recordInstance.getClass().getName(), e);
            }
        }
    }
}
