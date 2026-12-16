package com.dtflys.forest.reflection;

import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.exceptions.ForestRuntimeException;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 默认Forest对象工厂
 * <p>直接使用Java反射对Class进行实例化
 *
 * @author gongjun [dt_flys@hotmail.com]
 * @since 1.5.2
 */
public class DefaultObjectFactory implements ForestObjectFactory {

    private final Map<Class<?>, Object> forestObjectCache = new ConcurrentHashMap<>();

    /**
     * 框架中各种对象的构造方法
     */
    private final Map<Class<?>, ObjectConstructor> constructorMap = new ConcurrentHashMap<>();

    /**
     * 从缓存获取Forest接口对象实例
     *
     * @param clazz Forest对象接口类
     * @param <T>   Forest对象接口类泛型
     * @return Forest对象实例
     */
    protected <T> T getObjectFromCache(Class<T> clazz) {
        return (T) forestObjectCache.get(clazz);
    }


    /**
     * 获取Forest接口对象(默认方式)
     * <p>适用于Forest相关接口(非请求客户端接口)和回调函数的工厂接口
     * <p>当这些类没有实例的情况下，会先实例化并缓存下来，以后再取会通过缓存获取对象
     * <p>实例化方式：通过JDK反射去实例化对象
     *
     * @param clazz Forest对象接口类
     * @param <T>   Forest对象接口类泛型
     * @return Forest对象实例
     */
    @Override
    public <T> T getObject(final Class<T> clazz) {
        return getObject(clazz, null);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getObject(final Class<T> clazz, final ForestConfiguration configuration) {
        if (clazz == null) {
            return null;
        }
        Object obj = getObjectFromCache(clazz);
        if (obj != null) {
            return (T) obj;
        }

        final ObjectConstructor<T> constructor = constructorMap.get(clazz);
        if (constructor != null) {
            obj = constructor.construct();
            if (obj != null) {
                forestObjectCache.put(clazz, obj);
                return (T) obj;
            }
        }
        if (clazz.isInterface()) {
            return null;
        }
        // 优先尝试无参构造（保持既有单测与无参扩展点全局共享缓存语义）
        try {
            final Constructor<T> noArgConstructor = clazz.getDeclaredConstructor();
            noArgConstructor.setAccessible(true);
            obj = noArgConstructor.newInstance();
            final Object existing = forestObjectCache.putIfAbsent(clazz, obj);
            return (T) (existing != null ? existing : obj);
        } catch (NoSuchMethodException noArgMissing) {
            // 无无参构造时，若传入了 ForestConfiguration，则回退尝试单参 (ForestConfiguration) 构造并存入配置级隔离缓存
            if (configuration != null) {
                return instantiateWithConfiguration(clazz, configuration, noArgMissing);
            }
            throw new ForestRuntimeException(noArgMissing);
        } catch (InvocationTargetException e) {
            final Throwable target = e.getTargetException() != null ? e.getTargetException() : e;
            if (target instanceof ForestRuntimeException) {
                throw (ForestRuntimeException) target;
            }
            throw new ForestRuntimeException(target);
        } catch (InstantiationException | IllegalAccessException e) {
            throw new ForestRuntimeException(e);
        }
    }

    /**
     * 使用 {@code (ForestConfiguration)} 构造器实例化对象，并在当前 {@link ForestConfiguration} 实例级缓存中做 DCL 隔离发布，
     * 避免多配置实例共用同一对象工厂时发生配置串台。
     */
    @SuppressWarnings("unchecked")
    public static <T> T instantiateWithConfiguration(
            final Class<T> clazz,
            final ForestConfiguration configuration,
            final boolean cacheInConfig) {
        return instantiateWithConfigurationInternal(clazz, configuration, null, cacheInConfig);
    }

    private <T> T instantiateWithConfiguration(
            final Class<T> clazz,
            final ForestConfiguration configuration,
            final NoSuchMethodException noArgMissing) {
        return instantiateWithConfigurationInternal(clazz, configuration, noArgMissing, true);
    }

    @SuppressWarnings("unchecked")
    private static <T> T instantiateWithConfigurationInternal(
            final Class<T> clazz,
            final ForestConfiguration configuration,
            final NoSuchMethodException noArgMissing,
            final boolean cacheInConfig) {
        final Map<Class<?>, Object> configCache = cacheInConfig ? configuration.getConfigBoundObjectCache() : null;
        if (configCache != null) {
            final Object cached = configCache.get(clazz);
            if (cached != null) {
                return (T) cached;
            }
        }
        final Constructor<T> cfgConstructor = findConfigurationConstructor(clazz);
        if (cfgConstructor == null) {
            if (noArgMissing != null) {
                throw new ForestRuntimeException(
                        "[Forest] Failed to instantiate '" + clazz.getName()
                                + "': neither no-arg constructor nor (ForestConfiguration) constructor was found.",
                        noArgMissing);
            }
            throw new ForestRuntimeException(
                    "[Forest] Failed to instantiate '" + clazz.getName()
                            + "': neither no-arg constructor nor (ForestConfiguration) constructor was found.");
        }
        cfgConstructor.setAccessible(true);
        if (configCache == null) {
            return invokeConfigConstructor(cfgConstructor, configuration);
        }
        synchronized (configCache) {
            final Object cached = configCache.get(clazz);
            if (cached != null) {
                return (T) cached;
            }
            final T instance = invokeConfigConstructor(cfgConstructor, configuration);
            configCache.put(clazz, instance);
            return instance;
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> Constructor<T> findConfigurationConstructor(final Class<T> clazz) {
        try {
            return clazz.getDeclaredConstructor(ForestConfiguration.class);
        } catch (NoSuchMethodException ignored) {
            // 兼容子类声明超类参数构造器或特殊可见性场景
            for (Constructor<?> candidate : clazz.getDeclaredConstructors()) {
                final Class<?>[] pTypes = candidate.getParameterTypes();
                if (pTypes.length == 1 && pTypes[0].isAssignableFrom(ForestConfiguration.class)) {
                    return (Constructor<T>) candidate;
                }
            }
            return null;
        }
    }

    private static <T> T invokeConfigConstructor(
            final Constructor<T> constructor,
            final ForestConfiguration configuration) {
        try {
            return constructor.newInstance(configuration);
        } catch (InvocationTargetException e) {
            final Throwable target = e.getTargetException() != null ? e.getTargetException() : e;
            if (target instanceof ForestRuntimeException) {
                throw (ForestRuntimeException) target;
            }
            throw new ForestRuntimeException(target);
        } catch (InstantiationException | IllegalAccessException e) {
            throw new ForestRuntimeException(e);
        }
    }

    @Override
    public void registerConstructor(Class<?> cls, ObjectConstructor constructor) {
        constructorMap.put(cls, constructor);
    }

    @Override
    public void registerObject(Class<?> cls, Object o) {
        forestObjectCache.put(cls, o);
    }
}
