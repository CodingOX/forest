package com.dtflys.forest.http;

import cn.hutool.core.collection.CollectionUtil;
import com.dtflys.forest.annotation.SSEDataMessage;
import com.dtflys.forest.annotation.SSEEventMessage;
import com.dtflys.forest.annotation.SSEIdMessage;
import com.dtflys.forest.annotation.SSEMessage;
import com.dtflys.forest.annotation.SSERetryMessage;
import com.dtflys.forest.exceptions.ForestNetworkException;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.interceptor.Interceptor;
import com.dtflys.forest.interceptor.SSEInterceptor;
import com.dtflys.forest.logging.MdcContextUtils;
import com.dtflys.forest.reflection.MethodLifeCycleHandler;
import com.dtflys.forest.sse.EventSource;
import com.dtflys.forest.sse.ForestSSEListener;
import com.dtflys.forest.sse.SSEDefaultMessageFactory;
import com.dtflys.forest.sse.SSELinesMode;
import com.dtflys.forest.sse.SSEEventList;
import com.dtflys.forest.sse.SSEMessageConsumer;
import com.dtflys.forest.sse.SSEMessageConsumerWithSink;
import com.dtflys.forest.sse.SSEMessageFactory;
import com.dtflys.forest.sse.SSEMessageMethod;
import com.dtflys.forest.sse.SSEMessageResult;
import com.dtflys.forest.sse.SSEOnMessage;
import com.dtflys.forest.sse.SSEOnMessageWithSink;
import com.dtflys.forest.sse.SSESink;
import com.dtflys.forest.sse.SSEState;
import com.dtflys.forest.sse.SSEStringMessageConsumer;
import com.dtflys.forest.sse.SSEStringMessageConsumerWithSink;
import com.dtflys.forest.sse.sink.ConsumerSink;
import com.dtflys.forest.sse.sink.EmptySink;
import com.dtflys.forest.utils.ForestDataType;
import com.dtflys.forest.utils.ReflectUtils;
import com.dtflys.forest.utils.StringUtils;
import com.dtflys.forest.utils.TypeReference;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Forest SSE 控制器
 *
 * @since 1.6.0
 */
public class ForestSSE implements ForestSSEListener<ForestSSE> {

    protected volatile SSEState state = SSEState.INITIALIZED;

    protected ForestRequest<InputStream> request;

    protected Consumer<EventSource> onOpenConsumer;

    protected Consumer<EventSource> onCloseConsumer;

    protected Map<String, List<SSEStringMessageConsumerWithSink>> consumerMap = new ConcurrentHashMap<>();

    protected SSEOnMessageWithSink onMessageConsumer;

    protected SSEMessageFactory messageFactory;
    
    private volatile CompletableFuture<? extends ForestSSE> completableFuture;


    public static ForestSSE fromRequest(ForestRequest request) {
        ForestSSE sse = new ForestSSE();
        sse.init(request);
        return sse;
    }

    public static <T extends ForestSSE> T fromClass(ForestRequest request, Class<T> clazz) {
        T sse = request.getConfiguration().getForestObject(clazz, false);
        sse.init(request);
        return sse;
    }

    protected ForestSSE() {}

    /**
     * 初始化 SSE 控制器
     * 
     * @param request Forest 请求对象
     * @since 1.6.0
     */
    void init(final ForestRequest request) {
        if (this.request == null) {
            this.request = request;
            this.request.isSSE = true;
            this.request.setLifeCycleHandler(new MethodLifeCycleHandler<InputStream>(InputStream.class, InputStream.class) {});
            final Class<?> clazz = this.getClass();
            final Method[] methods = ReflectUtils.getMethods(clazz);
            final List<Interceptor> interceptors = request.getInterceptorChain().getInterceptors();
            for (final Interceptor interceptor : interceptors) {
                if (interceptor instanceof SSEInterceptor) {
                    final Class<?> interceptorClass = interceptor.getClass();
                    final Method[] interceptorMethods = ReflectUtils.getMethods(interceptorClass);
                    registerMethodArray(interceptor, interceptorMethods);
                }
            }
            registerMethodArray(this, methods);
        }
    }

    /**
     * 设置 SSE 消息工厂对象
     * 
     * @param messageFactory SSE 消息工厂对象实例
     * @return SSE 控制器自身对象
     * @since 1.6.4
     */
    public ForestSSE messageFactory(SSEMessageFactory messageFactory) {
        this.messageFactory = messageFactory;
        return this;
    }

    /**
     * 设置 SSE 消息工厂对象类型
     * 
     * @param clazz SSE 消息工厂对象类型
     * @return SSE 控制器自身对象
     * @since 1.6.4
     */
    public ForestSSE messageFactory(Class<? extends SSEMessageFactory> clazz) {
        this.messageFactory = request.getConfiguration().getForestObject(clazz, true);
        return this;
    }

    /**
     * 批量注册 SSE 控制器类中的消息处理方法
     * 
     * @param instance 方法所属实例
     * @param methods Java 方法数组
     */
    private void registerMethodArray(Object instance, final Method[] methods) {
        for (final Method method : methods) {
            final Annotation[] annArray = method.getAnnotations();
            for (final Annotation ann : annArray) {
                if (ann instanceof SSEMessage) {
                    registerMessageMethod(instance, method, ann, null);
                } else if (ann instanceof SSEDataMessage) {
                    registerMessageMethod(instance, method, ann, "data");
                } else if (ann instanceof SSEEventMessage) {
                    registerMessageMethod(instance, method, ann, "event");
                } else if (ann instanceof SSEIdMessage) {
                    registerMessageMethod(instance, method, ann, "id");
                } else if (ann instanceof SSERetryMessage) {
                    registerMessageMethod(instance, method, ann, "retry");
                }
            }
        }
    }

    /**
     * 注册 SSE 消息处理方法
     * 
     * @param instance 方法所属实例
     * @param method Java 方法对象
     * @param ann 注解对象
     * @param defaultName SSE 消息默认名称
     * @since 1.6.0
     */
    private void registerMessageMethod(Object instance, Method method, Annotation ann, String defaultName) {
        final Map<String, Object> attrs = ReflectUtils.getAttributesFromAnnotation(ann);
        final String valueRegex = String.valueOf(attrs.getOrDefault("valueRegex", ""));
        final String valuePrefix = String.valueOf(attrs.getOrDefault("valuePrefix", ""));
        final String valuePostfix = String.valueOf(attrs.getOrDefault("valuePostfix", ""));
        final String annName = defaultName != null ? defaultName : String.valueOf(attrs.getOrDefault("name", ""));
        final SSEMessageMethod sseMessageMethod = new SSEMessageMethod(this, instance, method);
        if (StringUtils.isEmpty(valueRegex) && StringUtils.isEmpty(valuePrefix) && StringUtils.isEmpty(valuePostfix)) {
            addConsumer(annName, (eventSource, name, value) -> sseMessageMethod.invoke(eventSource));
        } else {
            addConsumerMatches(annName, valueRegex, valuePrefix, valuePostfix,
                    (eventSource, name, value) -> sseMessageMethod.invoke(eventSource));
        }
    }



    /**
     * 添加字符串类型 SSE 消费者
     * 
     * @param name 消息名称
     * @param consumer 字符串类型 SSE 消息消费者
     * @return SSE 控制器自身对象
     * @since 1.6.0
     */
    public ForestSSE addConsumer(String name, SSEStringMessageConsumer consumer) {
        consumerMap.computeIfAbsent(name, k -> new CopyOnWriteArrayList<>()).add((event, n, v, sink) -> {
            consumer.onMessage(event, n, v);
        });
        return this;
    }

    public ForestSSE addConsumer(String name, SSEStringMessageConsumerWithSink consumer) {
        consumerMap.computeIfAbsent(name, k -> new CopyOnWriteArrayList<>()).add(consumer);
        return this;
    }


    /**
     * 添加通用类型 SSE 消费者
     * 
     * @param name 消息名称
     * @param valueType 值的类型: {@link Class}对象
     * @param consumer 通用类型 SSE 消息消费者
     * @return SSE 控制器自身对象
     * @param <T> 值的类型
     * @since 1.6.0
     */
    public <T> ForestSSE addConsumer(String name, Class<T> valueType, SSEMessageConsumer<T> consumer) {
        consumerMap.computeIfAbsent(name, k -> new CopyOnWriteArrayList<>()).add((event, n, v, sink) -> {
            if (valueType.isAssignableFrom(CharSequence.class)) {
                consumer.onMessage(event, n, (T) String.valueOf(v));
            } else {
                T encodedValue = event.value(valueType);
                consumer.onMessage(event, n, encodedValue);
            }
        });
        return this;
    }

    public <T> ForestSSE addConsumer(String name, Class<T> valueType, SSEMessageConsumerWithSink<T> consumer) {
        consumerMap.computeIfAbsent(name, k -> new CopyOnWriteArrayList<>()).add((event, n, v, sink) -> {
            if (valueType.isAssignableFrom(CharSequence.class)) {
                consumer.onMessage(event, n, (T) String.valueOf(v), sink);
            } else {
                T encodedValue = event.value(valueType);
                consumer.onMessage(event, n, encodedValue, sink);
            }
        });
        return this;
    }


    /**
     * 添加通用类型 SSE 消费者
     * 
     * @param name 消息名称
     * @param valueType 值的类型: {@link TypeReference}对象
     * @param consumer 通用类型 SSE 消息消费者
     * @return SSE 控制器自身对象
     * @param <T> 值的类型
     * @since 1.6.0
     */
    public <T> ForestSSE addConsumer(String name, TypeReference<T> valueType, SSEMessageConsumer<T> consumer) {
        consumerMap.computeIfAbsent(name, k -> new CopyOnWriteArrayList<>()).add((eventSource, n, v, sink) -> {
            T encodedValue = (T) request.getConfiguration().getConverter(ForestDataType.AUTO).convertToJavaObject(v, valueType);
            consumer.onMessage(eventSource, n, encodedValue);
        });
        return this;
    }


    /**
     * 添加带模式匹配的字符串类型 SSE 消费者
     * 
     * @param name 消息名称
     * @param matcher 模式匹配函数
     * @param consumer 字符串类型 SSE 消息消费者
     * @return SSE 控制器自身对象
     * @since 1.6.0
     */
    public ForestSSE addConsumer(String name, Function<EventSource, Boolean> matcher, SSEStringMessageConsumer consumer) {
        consumerMap.computeIfAbsent(name, k -> new CopyOnWriteArrayList<>()).add(new SSEStringMessageConsumerWithSink() {
            @Override
            public void onMessage(EventSource eventSource, String name, String value, SSESink sink) {
                consumer.onMessage(eventSource, name, value);
            }

            @Override
            public boolean matches(EventSource eventSource) {
                return matcher.apply(eventSource);
            }
        });
        return this;
    }

    public ForestSSE addConsumer(String name, Function<EventSource, Boolean> matcher, SSEStringMessageConsumerWithSink consumer) {
        consumerMap.computeIfAbsent(name, k -> new CopyOnWriteArrayList<>()).add(new SSEStringMessageConsumerWithSink() {
            @Override
            public void onMessage(EventSource eventSource, String name, String value, SSESink sink) {
                consumer.onMessage(eventSource, name, value, sink);
            }

            @Override
            public boolean matches(EventSource eventSource) {
                return matcher.apply(eventSource);
            }
        });

        return this;
    }


    /**
     * 添加匹配前缀的字符串类型 SSE 消费者
     * 
     * @param name 消息名称
     * @param valuePrefix 值的前缀
     * @param consumer 字符串类型 SSE 消息消费者
     * @return SSE 控制器自身对象
     * @since 1.6.0
     */
    public ForestSSE addConsumerMatchesPrefix(String name, String valuePrefix, SSEStringMessageConsumer consumer) {
        return addConsumer(name, eventSource -> eventSource.value().startsWith(valuePrefix), consumer);
    }

    public ForestSSE addConsumerMatchesPrefix(String name, String valuePrefix, SSEStringMessageConsumerWithSink consumer) {
        return addConsumer(name, eventSource -> eventSource.value().startsWith(valuePrefix), consumer);
    }


    /**
     * 添加匹配后缀的字符串类型 SSE 消费者
     * 
     * @param name 消息名称
     * @param valuePostfix 值的后缀
     * @param consumer 字符串类型 SSE 消息消费者
     * @return SSE 控制器自身对象
     * @since 1.6.0
     */
    public ForestSSE addConsumerMatchesPostfix(String name, String valuePostfix, SSEStringMessageConsumer consumer) {
        return addConsumer(name, eventSource -> eventSource.value().endsWith(valuePostfix), consumer);
    }

    public ForestSSE addConsumerMatchesPostfix(String name, String valuePostfix, SSEStringMessageConsumerWithSink consumer) {
        return addConsumer(name, eventSource -> eventSource.value().endsWith(valuePostfix), consumer);
    }


    /**
     * 添加带正则匹配的字符串类型 SSE 消费者
     * 
     * @param name 消息名称
     * @param valueRegex 正则表达式
     * @param consumer 字符串类型 SSE 消息消费者
     * @return SSE 控制器自身对象
     * @since 1.6.0
     */
    public ForestSSE addConsumerMatches(String name, String valueRegex, SSEStringMessageConsumer consumer) {
        return addConsumer(name, eventSource -> eventSource.value().matches(valueRegex), consumer);
    }

    /**
     * 添加带正则匹配、前缀匹配、以及后缀匹配的字符串类型 SSE 消费者
     * 
     * @param name 消息名称
     * @param valueRegex 正则表达式
     * @param valuePrefix 值的前缀
     * @param valuePostfix 值的后缀
     * @param consumer 字符串类型 SSE 消息消费者
     * @return SSE 控制器自身对象
     * @since 1.6.0
     */
    public ForestSSE addConsumerMatches(String name, String valueRegex, String valuePrefix, String valuePostfix, SSEStringMessageConsumer consumer) {
        return addConsumer(name, eventSource -> {
            final String value = eventSource.value();
            if (StringUtils.isNotEmpty(valueRegex)) {
                if (!value.matches(valueRegex)) {
                    return false;
                }
            }
            if (StringUtils.isNotEmpty(valuePrefix)) {
                if (!value.startsWith(valuePrefix)) {
                    return false;
                }
            }
            if (StringUtils.isNotEmpty(valuePostfix)) {
                if (!value.endsWith(valuePostfix)) {
                    return false;
                }
            }
            return true;
        }, consumer);
    }

    /**
     * 设置监听打开的回调函数: 该回调函数会在 SSE 开始监听时执行
     * 
     * @param onOpenConsumer 回调函数
     * @return SSE 控制器自身对象
     * @since 1.6.0
     */
    public ForestSSE setOnOpen(Consumer<EventSource> onOpenConsumer) {
        this.onOpenConsumer = onOpenConsumer;
        return this;
    }

    /**
     * 设置监听关闭的回调函数: 该回调函数会在 SSE 结束监听时执行
     * 
     * @param onCloseConsumer 回调函数
     * @return SSE 控制器自身对象
     * @since 1.6.0
     */
    public ForestSSE setOnClose(Consumer<EventSource> onCloseConsumer) {
        this.onCloseConsumer = onCloseConsumer;
        return this;
    }

    public ForestSSE setOnMessage(SSEOnMessage onMessageConsumer) {
        this.onMessageConsumer = (event, sink) -> {
            onMessageConsumer.onMessage(event);
        };
        return this;
    }

    public ForestSSE setOnMessage(SSEOnMessageWithSink onMessageConsumer) {
        this.onMessageConsumer = onMessageConsumer;
        return this;
    }


    /**
     * 添加监听 data 事件的回调函数: 该回调函数会在 SSE 监听到 name 为 data 的消息时执行
     * 
     * @param consumer 回调函数
     * @return SSE 控制器自身对象
     * @since 1.6.0
     */
    public ForestSSE addOnData(SSEStringMessageConsumer consumer) {
        return addConsumer("data", consumer);
    }

    public ForestSSE addOnData(SSEStringMessageConsumerWithSink consumer) {
        return addConsumer("data", consumer);
    }


    /**
     * 添加监听 data 事件的回调函数: 该回调函数会在 SSE 监听到 name 为 data 的消息时执行，并且将值转换为给的类型的对象
     * 
     * @param valueClass 值的类型: {@link Class}对象
     * @param consumer 回调函数
     * @return SSE 控制器自身对象
     * @param <T> 值的类型
     * @since 1.6.0
     */
    public <T> ForestSSE addOnData(Class<T> valueClass, SSEMessageConsumer<T> consumer) {
        return addConsumer("data", valueClass, consumer);
    }

    public <T> ForestSSE addOnData(Class<T> valueClass, SSEMessageConsumerWithSink<T> consumer) {
        return addConsumer("data", valueClass, consumer);
    }


    /**
     * 添加匹配值前缀的监听 data 事件的回调函数: 该回调函数会在 SSE 监听到 name 为 data 的消息，并且值能匹配给定前缀时才会执行
     * 
     * @param valuePrefix 值的前缀
     * @param consumer 回调函数
     * @return SSE 控制器自身对象
     * @since 1.6.0
     */
    public ForestSSE addOnDataMatchesPrefix(String valuePrefix, SSEStringMessageConsumer consumer) {
        return addConsumerMatchesPrefix("data", valuePrefix, consumer);
    }

    public ForestSSE addOnDataMatchesPrefix(String valuePrefix, SSEStringMessageConsumerWithSink consumer) {
        return addConsumerMatchesPrefix("data", valuePrefix, consumer);
    }

    
    /**
     * 添加匹配值后缀的监听 data 事件的回调函数: 该回调函数会在 SSE 监听到 name 为 data 的消息，并且值能匹配给定的后缀时才会执行
     * 
     * @param valuePostfix 值的后缀
     * @param consumer 回调函数
     * @return SSE 控制器自身对象
     * @since 1.6.0
     */
    public ForestSSE addOnDataMatchesPostfix(String valuePostfix, SSEStringMessageConsumer consumer) {
        return addConsumerMatchesPostfix("data", valuePostfix, consumer);
    }

    public ForestSSE addOnDataMatchesPostfix(String valuePostfix, SSEStringMessageConsumerWithSink consumer) {
        return addConsumerMatchesPostfix("data", valuePostfix, consumer);
    }


    /**
     * 添加监听 event 事件的回调函数: 该回调函数会在 SSE 监听到 name 为 event 的消息时执行
     * 
     * @param consumer 回调函数
     * @return SSE 控制器自身对象
     * @since 1.6.0
     */
    public ForestSSE addOnEvent(SSEStringMessageConsumer consumer) {
        return addConsumer("event", consumer);
    }

    public ForestSSE addOnEvent(SSEStringMessageConsumerWithSink consumer) {
        return addConsumer("event", consumer);
    }


    /**
     * 添加监听 event 事件的回调函数: 该回调函数会在 SSE 监听到 name 为 event 的消息时执行，并且将值转换为给的类型的对象
     * 
     * @param valueClass 值的类型: {@link Class}对象
     * @param consumer 回调函数
     * @return SSE 控制器自身对象
     * @param <T> 值的类型
     * @since 1.6.0
     */
    public <T> ForestSSE addOnEvent(Class<T> valueClass, SSEMessageConsumer<T> consumer) {
        return addConsumer("event", valueClass, consumer);
    }

    public <T> ForestSSE addOnEvent(Class<T> valueClass, SSEMessageConsumerWithSink<T> consumer) {
        return addConsumer("event", valueClass, consumer);
    }


    /**
     * 添加匹配值前缀的监听 event 事件的回调函数: 该回调函数会在 SSE 监听到 name 为 event 的消息，并且值能匹配给定前缀时才会执行
     *
     * @param valuePrefix 值的前缀
     * @param consumer 回调函数
     * @return SSE 控制器自身对象
     * @since 1.6.0
     */
    public ForestSSE addOnEventMatchesPrefix(String valuePrefix, SSEStringMessageConsumer consumer) {
        return addConsumerMatchesPrefix("event", valuePrefix, consumer);
    }

    public ForestSSE addOnEventMatchesPrefix(String valuePrefix, SSEStringMessageConsumerWithSink consumer) {
        return addConsumerMatchesPrefix("event", valuePrefix, consumer);
    }


    /**
     * 添加匹配值后缀的监听 event 事件的回调函数: 该回调函数会在 SSE 监听到 name 为 event 的消息，并且值能匹配给定的后缀时才会执行
     * 
     * @param valuePostfix 值的后缀
     * @param consumer 回调函数
     * @return SSE 控制器自身对象
     * @since 1.6.0
     */
    public ForestSSE addOnEventMatchesPostfix(String valuePostfix, SSEStringMessageConsumer consumer) {
        return addConsumerMatchesPostfix("event", valuePostfix, consumer);
    }

    public ForestSSE addOnEventMatchesPostfix(String valuePostfix, SSEStringMessageConsumerWithSink consumer) {
        return addConsumerMatchesPostfix("event", valuePostfix, consumer);
    }


    /**
     * 添加监听 id 事件的回调函数: 该回调函数会在 SSE 监听到 name 为 id 的消息时执行
     * 
     * @param consumer 回调函数
     * @return SSE 控制器自身对象
     * @since 1.6.0
     */
    public ForestSSE addOnId(SSEStringMessageConsumer consumer) {
        return addConsumer("id", consumer);
    }

    public ForestSSE addOnId(SSEStringMessageConsumerWithSink consumer) {
        return addConsumer("id", consumer);
    }


    /**
     * 添加监听 id 事件的回调函数: 该回调函数会在 SSE 监听到 name 为 id 的消息时执行，并且将值转换为给的类型的对象
     *
     * @param valueClass 值的类型: {@link Class}对象
     * @param consumer 回调函数
     * @return SSE 控制器自身对象
     * @param <T> 值的类型
     * @since 1.6.0
     */
    public <T> ForestSSE addOnId(Class<T> valueClass, SSEMessageConsumer<T> consumer) {
        return addConsumer("id", valueClass, consumer);
    }

    public <T> ForestSSE addOnId(Class<T> valueClass, SSEMessageConsumerWithSink<T> consumer) {
        return addConsumer("id", valueClass, consumer);
    }


    /**
     * 添加匹配值前缀的监听 id 事件的回调函数: 该回调函数会在 SSE 监听到 name 为 id 的消息，并且值能匹配给定前缀时才会执行
     * 
     * @param valuePrefix 值的前缀
     * @param consumer 回调函数
     * @return SSE 控制器自身对象
     * @since 1.6.0
     */
    public ForestSSE addOnIdMatchesPrefix(String valuePrefix, SSEStringMessageConsumer consumer) {
        return addConsumerMatchesPrefix("id", valuePrefix, consumer);
    }

    public ForestSSE addOnIdMatchesPrefix(String valuePrefix, SSEStringMessageConsumerWithSink consumer) {
        return addConsumerMatchesPrefix("id", valuePrefix, consumer);
    }


    /**
     * 添加匹配值后缀的监听 id 事件的回调函数: 该回调函数会在 SSE 监听到 name 为 id 的消息，并且值能匹配给定的后缀时才会执行
     * 
     * @param valuePostfix 值的后缀
     * @param consumer 回调函数
     * @return SSE 控制器自身对象
     * @since 1.6.0
     */
    public ForestSSE addOnIdMatchesPostfix(String valuePostfix, SSEStringMessageConsumer consumer) {
        return addConsumerMatchesPostfix("id", valuePostfix, consumer);
    }

    public ForestSSE addOnIdMatchesPostfix(String valuePostfix, SSEStringMessageConsumerWithSink consumer) {
        return addConsumerMatchesPostfix("id", valuePostfix, consumer);
    }


    /**
     * 添加监听 retry 事件的回调函数: 该回调函数会在 SSE 监听到 name 为 retry 的消息时执行
     * 
     * @param consumer 回调函数
     * @return SSE 控制器自身对象
     * @since 1.6.0
     */
    public ForestSSE addOnRetry(SSEStringMessageConsumer consumer) {
        return addConsumer("retry", consumer);
    }

    public ForestSSE addOnRetry(SSEStringMessageConsumerWithSink consumer) {
        return addConsumer("retry", consumer);
    }


    /**
     * 添加监听 retry 事件的回调函数: 该回调函数会在 SSE 监听到 name 为 retry 的消息时执行，并且将值转换为给的类型的对象
     * 
     * @param valueClass 值的类型: {@link Class}对象
     * @param consumer 回调函数
     * @return SSE 控制器自身对象
     * @param <T> 值的类型
     * @since 1.6.0
     */
    public <T> ForestSSE addOnRetry(Class<T> valueClass, SSEMessageConsumer<T> consumer) {
        return addConsumer("retry", valueClass, consumer);
    }

    public <T> ForestSSE addOnRetry(Class<T> valueClass, SSEMessageConsumerWithSink<T> consumer) {
        return addConsumer("retry", valueClass, consumer);
    }


    /**
     * 添加匹配值后缀的监听 retry 事件的回调函数: 该回调函数会在 SSE 监听到 name 为 retry 的消息，并且值能匹配给定的后缀时才会执行
     *
     * @param valuePrefix 值的前缀
     * @param consumer 回调函数
     * @return SSE 控制器自身对象
     * @since 1.6.0
     */
    public ForestSSE addOnRetryMatchesPrefix(String valuePrefix, SSEStringMessageConsumer consumer) {
        return addConsumerMatchesPrefix("retry", valuePrefix, consumer);
    }

    public ForestSSE addOnRetryMatchesPrefix(String valuePrefix, SSEStringMessageConsumerWithSink consumer) {
        return addConsumerMatchesPrefix("retry", valuePrefix, consumer);
    }


    /**
     * 添加匹配值后缀的监听 retry 事件的回调函数: 该回调函数会在 SSE 监听到 name 为 retry 的消息，并且值能匹配给定的后缀时才会执行
     * 
     * @param valuePostfix 值的后缀
     * @param consumer 回调函数
     * @return SSE 控制器自身对象
     * @since 1.6.0
     */
    public ForestSSE addOnRetryMatchesPostfix(String valuePostfix, SSEStringMessageConsumer consumer) {
        return addConsumerMatchesPostfix("retry", valuePostfix, consumer);
    }

    public ForestSSE addOnRetryMatchesPostfix(String valuePostfix, SSEStringMessageConsumerWithSink consumer) {
        return addConsumerMatchesPostfix("retry", valuePostfix, consumer);
    }


    private void doOnOpen(final EventSource eventSource) {
        final List<Interceptor> interceptors = eventSource.request().getInterceptorChain().getInterceptors();
        for (Interceptor interceptor : interceptors) {
            if (interceptor instanceof SSEInterceptor) {
                ((SSEInterceptor) interceptor).onSSEOpen(eventSource);
            }
        }
        onOpen(eventSource);
        if (onOpenConsumer != null) {
            onOpenConsumer.accept(eventSource);
        }
    }

    /**
     * 监听打开回调函数：在开始 SSE 数据流监听的时候调用
     * 
     * @param eventSource 消息源
     * @since 1.6.0
     */
    protected void onOpen(EventSource eventSource) {
    }
    
    private void doOnClose(final EventSource eventSource) {
        final ForestRequest request = eventSource.request();
        final ForestResponse response = eventSource.response();
        try {
            final List<Interceptor> interceptors = request.getInterceptorChain().getInterceptors();
            for (Interceptor interceptor : interceptors) {
                if (interceptor instanceof SSEInterceptor) {
                    ((SSEInterceptor) interceptor).onSSEClose(eventSource);
                }
            }
            if (onCloseConsumer != null) {
                onCloseConsumer.accept(eventSource);
            }
            onClose(eventSource);
        } finally {
            response.close();
            state = SSEState.CLOSED;
        }
    }

    /**
     * 监听关闭回调函数：在结束 SSE 数据流监听的时候调用
     * 
     * @param eventSource 消息源
     * @since 1.6.0
     */
    protected void onClose(EventSource eventSource) {
    }
    
    
    private void doOnReceiveEventSource(SSEEventList event, EventSource eventSource, String name, String value, SSESink sink) {
        final List<SSEStringMessageConsumerWithSink> consumers = consumerMap.get(name);
        if (CollectionUtil.isEmpty(consumers)) {
            return;
        }
        for (final SSEStringMessageConsumerWithSink consumer : consumers) {
            if (!consumer.matches(eventSource)) {
                continue;
            }
            consumer.onMessage(eventSource, name, value, sink);
            if (state != SSEState.LISTENING || SSEMessageResult.CLOSE.equals(eventSource.messageResult())) {
                return;
            }
        }
    }
    
    private void doOnMessage(EventSource eventSource, String name, String value, SSESink sink) {
        final List<Interceptor> interceptors = eventSource.request().getInterceptorChain().getInterceptors();
        for (Interceptor interceptor : interceptors) {
            if (interceptor instanceof SSEInterceptor) {
                SSEInterceptor sseInterceptor = (SSEInterceptor) interceptor;
                sseInterceptor.onMessage(eventSource);
                sseInterceptor.onMessage(eventSource, name, value);
            }
        }

        onMessage(eventSource, sink);
        onMessage(eventSource, name, value);

        if (onMessageConsumer != null) {
            onMessageConsumer.onMessage(eventSource, sink);
            if (state != SSEState.LISTENING || SSEMessageResult.CLOSE.equals(eventSource.messageResult())) {
                return;
            }
        }
    }
    

    /**
     * 消息回调函数：在接收到 SSE 消息后调用
     * 
     * @param event 消息源
     * @param name 名称
     * @param value 值
     * @since 1.6.0
     */
    @Override
    public void onMessage(EventSource event, String name, String value) {
    }

    @Override
    public void onMessage(EventSource event, String name, String value, SSESink sink) {
        onMessage(event, name, value);
    }


    /**
     * 消息回调函数：在接收到 SSE 消息后调用
     * 
     * @param event 消息源
     * @since 1.6.4
     */
    public void onMessage(EventSource event) {
    }

    public void onMessage(EventSource event, SSESink sink) {
        onMessage(event);
    }


    /**
     * 获取 Forest 请求对象
     * 
     * @return Forest 请求对象
     * @since 1.6.0
     */
    @Override
    public ForestRequest getRequest() {
        return this.request;
    }


    /**
     * 解析事件源
     * 
     * @param response Forest 响应对象
     * @param line 字符串行
     * @return {@link EventSource}事件源对象
     */
    private EventSource parseEventSource(SSEEventList eventList, ForestResponse response, String line) {
        return messageFactory.createEventSource(eventList, this, response, line);
    }
    
    private void decodeLines(final SSELinesMode mode, final ForestResponse<InputStream> response, final InputStream in, final String charset, final SSESink sink) {
        switch (mode) {
            case SINGLE_LINE:
                decodeLinesWithSingleLineMode(response, in ,charset, sink);
                break;
            case MULTI_LINES:
                decodeLinesWithMultiLinesMode(response, in ,charset, sink);
                break;
            case AUTO:
                decodeLinesWithAutoMode(response, in ,charset, sink);
                break;
        }
    }
    
    protected void decodeLinesWithAutoMode(final ForestResponse<InputStream> response, final InputStream in, final String charset, final SSESink sink) {
        String line = null;
        EventSource lastEventSource = null;


        try {
            final InputStreamReader isr = new InputStreamReader(in, charset);
            final BufferedReader reader = new BufferedReader(isr);

            line = reader.readLine();
            // 忽略开头的空白行
            if (StringUtils.isBlank(line)) {
                do {
                    line = reader.readLine();
                } while (StringUtils.isBlank(line));
            }

            final char firstChar = line.charAt(0);
            // 检测第一行的第一个字符
            if (firstChar == '[' || firstChar == '{' || firstChar == '<' || firstChar == '"' || firstChar == '\'' ) {
                if (StringUtils.isNotBlank(line)) {
                    final EventSource eventSource = parseEventSource(null, response, line);
                    doOnMessage(eventSource, eventSource.name(), line, sink);
                    doOnReceiveEventSource(null, eventSource, eventSource.name(), eventSource.value(), sink);
                    if (SSEState.LISTENING != state) {
                        return;
                    }
                }
                readSingleLine(response, reader, sink);
            } else {
                SSEEventList eventList = new SSEEventList(this, request, response);
                if (StringUtils.isNotBlank(line)) {
                    final EventSource eventSource = parseEventSource(eventList, response, line);
                    doOnReceiveEventSource(eventList, eventSource, eventSource.name(), eventSource.value(), sink);
                    lastEventSource = eventSource;
                    if (SSEState.LISTENING != state) {
                        return;
                    }
                }
                lastEventSource = readMultiLines(eventList, response, reader, sink);
            }
        } catch (IOException e) {
            throw new ForestRuntimeException(e);
        } finally {
            if (lastEventSource != null) {
                doOnMessage(lastEventSource, lastEventSource.name(), lastEventSource.rawData(), sink);
            }
            final EventSource closeEventSource = new EventSource(null, this, "close", request, response);
            doOnClose(closeEventSource);
        }
    }
    
    protected EventSource readMultiLines(SSEEventList eventList, final ForestResponse<InputStream> response, final BufferedReader reader, SSESink sink) throws IOException {
        String line = null;
        EventSource lastEventSource = null;
        eventList = eventList == null ? new SSEEventList(this, request, response) : eventList;
        
        if (eventList.size() > SSEEventList.MAX_EVENTS_CAPACITY) {
            readSingleLine(response, reader, sink);
            return lastEventSource;
        }
        
        while ((line = reader.readLine()) != null) {
            if (StringUtils.isBlank(line)) {
                if (lastEventSource != null) {
                    doOnMessage(lastEventSource, lastEventSource.name(), lastEventSource.value(), sink);
                    lastEventSource = null;
                    eventList = new SSEEventList(this, request, response);
                }
                continue;
            }

            final char firstChar = line.trim().charAt(0);
            EventSource eventSource = null;
            if (firstChar == '[' || firstChar == '{' || firstChar == '<' || firstChar == '"' || firstChar == '\'') {
                eventSource = new EventSource(eventList, this, "", request, response, line, line);
            } else {
                final String[] group = line.split("\\:", 2);
                if (group.length == 1) {
                    eventSource = new EventSource(eventList, this, "", request, response, line, line);
                } else {
                    final String name = group[0].trim();
                    final String data = StringUtils.trimBegin(group[1]);
                    if (eventList.contains(name)) {
                        if (lastEventSource != null) {
                            doOnMessage(lastEventSource, lastEventSource.name(), lastEventSource.value(), sink);
                            if (state != SSEState.LISTENING || SSEMessageResult.CLOSE.equals(lastEventSource.messageResult())) {
                                return null;
                            }
                            eventList = new SSEEventList(this, request, response);
                            EventSource thisEvent = new EventSource(eventList, this, name, request, response, line, data);
                            doOnReceiveEventSource(eventList, thisEvent, thisEvent.name(), thisEvent.value(), sink);
                            if (state != SSEState.LISTENING || SSEMessageResult.CLOSE.equals(thisEvent.messageResult())) {
                                return thisEvent;
                            }
                            lastEventSource = null;
                            continue;
                        } else {
                            EventSource event = eventList.lastEventSource();
                            if (event != null) {
                                doOnMessage(event, event.name(), event.value(), sink);
                                if (state != SSEState.LISTENING || SSEMessageResult.CLOSE.equals(event.messageResult())) {
                                    return null;
                                }
                            }
                            eventList = new SSEEventList(this, request, response);
                            EventSource thisEvent = new EventSource(eventList, this, name, request, response, line, data);
                            doOnReceiveEventSource(eventList, thisEvent, thisEvent.name(), thisEvent.value(), sink);
                            if (state != SSEState.LISTENING || SSEMessageResult.CLOSE.equals(thisEvent.messageResult())) {
                                return thisEvent;
                            }
                            lastEventSource = null;
                            continue;
                        }
                    } else {
                        eventSource = new EventSource(eventList, this, name, request, response, line, data);
                    }
                }
            }

            doOnReceiveEventSource(eventList, eventSource, eventSource.name(), eventSource.value(), sink);
            lastEventSource = eventSource;
            if (SSEState.LISTENING != state) {
                break;
            }
        }
        if (lastEventSource == null && !eventList.isEmpty()) {
            return eventList.lastEventSource();
        }
        return lastEventSource;
    }



    protected void decodeLinesWithMultiLinesMode(final ForestResponse<InputStream> response, final InputStream in, final String charset, final SSESink sink) {
        EventSource lastEventSource = null;

        try {
            final InputStreamReader isr = new InputStreamReader(in, charset);
            final BufferedReader reader = new BufferedReader(isr);
            lastEventSource = readMultiLines(null, response, reader, sink);
        } catch (IOException e) {
            throw new ForestRuntimeException(e);
        } finally {
            if (lastEventSource != null) {
                doOnMessage(lastEventSource, lastEventSource.name(), lastEventSource.rawData(), sink);
            }
            final EventSource closeEventSource = new EventSource(null, this, "close", request, response);
            doOnClose(closeEventSource);
        }
    }
    
    protected void readSingleLine(final ForestResponse<InputStream> response, final BufferedReader reader, final SSESink sink) throws IOException {
        String line = null;
        while ((line = reader.readLine()) != null) {
            if (StringUtils.isBlank(line)) {
                continue;
            }
            final EventSource eventSource = parseEventSource(null, response, line);
            doOnMessage(eventSource, eventSource.name(), line, sink);
            doOnReceiveEventSource(null, eventSource, eventSource.name(), eventSource.value(), sink);
            if (SSEState.LISTENING != state) {
                break;
            }
        }
    }

    protected void decodeLinesWithSingleLineMode(final ForestResponse<InputStream> response, final InputStream in, final String charset, final SSESink sink) {
        try {
            final InputStreamReader isr = new InputStreamReader(in, charset);
            final BufferedReader reader = new BufferedReader(isr);
            readSingleLine(response, reader, sink);
        } catch (IOException e) {
            throw new ForestRuntimeException(e);
        } finally {
            final EventSource closeEventSource = new EventSource(null, this, "close", request, response);
            doOnClose(closeEventSource);
        }
    }

    /**
     * 开始对 SSE 数据流进行监听
     *
     * @return SSE 控制器自身对象
     * @param <R> 自身类型
     * @since 1.6.0
     */
    @Override
    public <R extends ForestSSE> R listen() {
        return listen(SSELinesMode.AUTO, null);
    }

    @Override
    public <R extends ForestSSE> R listen(Consumer<Object> consumer) {
        return listen(SSELinesMode.AUTO, consumer);
    }

    /**
     * SSE 错误响应未注册 onError 时允许安全预读缓存的最大字节数（1 MiB），
     * 既保证抛出的 ForestNetworkException.getResponse().readAsString() 可读，又避免超大响应体占满内存
     */
    private static final long MAX_ERROR_BODY_BUFFER_BYTES = 1024 * 1024L;

    /**
     * 在释放 SSE 错误响应底层连接前缓冲常规大小的错误体字节，确保归还连接池的同时保留异常响应可读性
     */
    private void bufferErrorBodySafely(final ForestResponse<?> response) {
        try {
            if (response.isReceivedResponseData()
                    && !response.isClosed()
                    && response.getContentLength() <= MAX_ERROR_BODY_BUFFER_BYTES) {
                response.getByteArray();
            }
        } catch (Throwable ignored) {
            // 忽略错误体预读异常，由 finally 兜底释放连接
        } finally {
            response.close();
        }
    }

    /**
     * 判断最终返回至 SSE 监听入口的响应是否属于非预期非 2xx（如 304 或关闭自动重定向后的 302）。
     * 该检查放在重定向执行完毕之后，避免干扰正常 3xx 跳转与重试链路，并保留请求级/全局自定义 successWhen 的判定权。
     */
    private boolean isUnexpectedFinalNon2xx(final ForestResponse<InputStream> response) {
        if (response.status_2xx()) {
            return false;
        }
        if (request.getSuccessWhen() != null) {
            return false;
        }
        if (request.getConfiguration() != null && request.getConfiguration().getSuccessWhen() != null) {
            return false;
        }
        return true;
    }

    /**
     * 开始对 SSE 数据流进行监听
     * 
     * @return SSE 控制器自身对象
     * @param <R> 自身类型
     * @since 1.6.4
     */
    @Override
    public <R extends ForestSSE> R listen(SSELinesMode mode, Consumer<Object> consumer) {
        final boolean isAsync = this.request.isAsync();
        state = SSEState.REQUESTING;
        ForestResponse<InputStream> response;
        if (messageFactory == null) {
            messageFactory = new SSEDefaultMessageFactory();
        }
        final SSESink sink = consumer == null ? new EmptySink() : new ConsumerSink(consumer);
        if (isAsync) {
            try {
                response = this.request.executeAsCompletableFuture(new TypeReference<ForestResponse<InputStream>>() {}).get();
            } catch (InterruptedException | ExecutionException e) {
                throw new ForestRuntimeException(e);
            }
        } else {
            response = this.request.execute(new TypeReference<ForestResponse<InputStream>>() {});
        }
        if (response == null) {
            return (R) this;
        }
        if (response.isError()) {
            state = SSEState.CLOSED;
            // request.execute(...) 内部已由 MethodLifeCycleHandler#handleError 触发过拦截器与 request.onError，
            // 若调用方已注册 onError 回调则关闭响应释放底层连接后结束监听，避免连接泄漏及重复回调/误入 onOpen
            if (request.getOnError() != null) {
                response.close();
                return (R) this;
            }
            // 未注册 onError 时先缓冲常规错误体再关闭底层连接，避免流占用连接池同时保持异常响应可读
            bufferErrorBodySafely(response);
            final Throwable th = response.getException();
            if (th != null) {
                throw th instanceof ForestRuntimeException
                        ? (ForestRuntimeException) th
                        : new ForestRuntimeException(th);
            }
            // HTTP 非 2xx（如 401/429/500）且未注册 onError 时，显式抛出 ForestNetworkException 避免静默吞错
            final ForestNetworkException networkException =
                    new ForestNetworkException("", response.getStatusCode(), response);
            response.setException(networkException);
            throw networkException;
        }
        if (isUnexpectedFinalNon2xx(response)) {
            state = SSEState.CLOSED;
            final ForestNetworkException networkException =
                    new ForestNetworkException("", response.getStatusCode(), response);
            response.setException(networkException);
            try {
                if (request.getOnError() != null) {
                    request.getInterceptorChain().onError(networkException, request, response);
                    request.getOnError().onError(networkException, request, response);
                    return (R) this;
                }
                bufferErrorBodySafely(response);
                request.getInterceptorChain().onError(networkException, request, response);
            } finally {
                response.close();
            }
            throw networkException;
        }
        state = SSEState.LISTENING;
        final EventSource openEventSource = new EventSource(null, this, "open", request, response);
        this.doOnOpen(openEventSource);
        if (SSEState.LISTENING != state || SSEMessageResult.CLOSE.equals(openEventSource.messageResult())) {
            final EventSource closeEventSource = new EventSource(null, this, "close", request, response);
            doOnClose(closeEventSource);
            return (R) this;
        }
        try {
            final String charset = Optional.ofNullable(response.getCharset()).orElse("UTF-8");
            response.openStream((in, res) -> {
                decodeLines(mode, response, in, charset, sink);
            });
        } catch (Exception e) {
            response.close();
            throw new ForestRuntimeException(e);
        }
        return (R) this;
    }

    /**
     * 开始对 SSE 数据流进行异步监听
     * 
     * @return SSE 控制器自身对象
     * @param <R> 自身类型
     * @since 1.6.0
     */
    @Override
    public <R extends ForestSSE> R asyncListen() {
        return asyncListen(SSELinesMode.AUTO);
    }

    /**
     * 开始对 SSE 事件流进行异步监听
     *
     * @param linesMode 行模式
     * @return ForestSSEListener 或其子类对象
     * @param <R> 自身类型
     * @since 1.6.4
     */
    @Override
    public <R extends ForestSSE> R asyncListen(SSELinesMode linesMode) {
        completableFuture = CompletableFuture.supplyAsync(
                MdcContextUtils.wrapSupplier(() -> listen(linesMode)));
        return (R) this;
    }

    /**
     * 开始对 SSE 事件流在线程池中进行异步监听
     *
     * @param pool 线程池
     * @return ForestSSEListener 或其子类对象
     * @param <R> 自身类型
     * @since 1.6.0
     */
    @Override
    public <R extends ForestSSE> R asyncListen(ExecutorService pool) {
        return asyncListen(SSELinesMode.AUTO, pool);
    }

    /**
     * 开始对 SSE 数据流在线程池中进行异步监听
     *
     * @param linesMode 行模式
     * @param pool 线程池
     * @return SSE 控制器自身对象
     * @param <R> 自身类型
     * @since 1.6.4
     */
    @Override
    public <R extends ForestSSE> R asyncListen(SSELinesMode linesMode, ExecutorService pool) {
        completableFuture = CompletableFuture.supplyAsync(
                MdcContextUtils.wrapSupplier(() -> listen(linesMode)), pool);
        return (R) this;
    }

    @Override
    public <R extends ForestSSE> R await() {
        if (completableFuture != null) {
            completableFuture.join();
        }
        return (R) this;
    }

    @Override
    public <R extends ForestSSE> R close() {
        state = SSEState.CLOSING;
        return (R) this;
    }
}
