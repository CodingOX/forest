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

package com.dtflys.forest.config;

import com.dtflys.forest.backend.HttpBackend;
import com.dtflys.forest.backend.HttpBackendSelector;
import com.dtflys.forest.callback.AddressSource;
import com.dtflys.forest.callback.RetryWhen;
import com.dtflys.forest.callback.SuccessWhen;
import com.dtflys.forest.converter.ForestConverter;
import com.dtflys.forest.converter.auto.DefaultAutoConverter;
import com.dtflys.forest.converter.binary.DefaultBinaryConverter;
import com.dtflys.forest.converter.form.DefaultFormConvertor;
import com.dtflys.forest.converter.json.ForestJsonConverter;
import com.dtflys.forest.converter.json.JSONConverterSelector;
import com.dtflys.forest.converter.protobuf.ForestProtobufConverter;
import com.dtflys.forest.converter.protobuf.ForestProtobufConverterManager;
import com.dtflys.forest.converter.text.DefaultTextConverter;
import com.dtflys.forest.converter.xml.ForestXmlConverter;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.filter.EncodeFilter;
import com.dtflys.forest.filter.EncodeFormFilter;
import com.dtflys.forest.filter.EncodePathFilter;
import com.dtflys.forest.filter.EncodeQueryFilter;
import com.dtflys.forest.filter.EncodeUserInfoFilter;
import com.dtflys.forest.filter.Filter;
import com.dtflys.forest.filter.JSONFilter;
import com.dtflys.forest.filter.XmlFilter;
import com.dtflys.forest.result.ByteArrayResultHandler;
import com.dtflys.forest.result.FutureResultHandler;
import com.dtflys.forest.result.InputStreamResultHandler;
import com.dtflys.forest.result.ResponseResultHandler;
import com.dtflys.forest.result.ResultTypeHandler;
import com.dtflys.forest.result.ResultTypeHandlerManager;
import com.dtflys.forest.http.*;
import com.dtflys.forest.http.cookie.ForestCookieStorage;
import com.dtflys.forest.http.cookie.MemoryCookieStorage;
import com.dtflys.forest.interceptor.DefaultInterceptorFactory;
import com.dtflys.forest.interceptor.Interceptor;
import com.dtflys.forest.interceptor.InterceptorFactory;
import com.dtflys.forest.logging.DefaultLogHandler;
import com.dtflys.forest.logging.ForestLogHandler;
import com.dtflys.forest.logging.ForestLogger;
import com.dtflys.forest.mapping.AbstractVariableScope;
import com.dtflys.forest.mapping.MappingTemplate;
import com.dtflys.forest.pool.FixedRequestPool;
import com.dtflys.forest.pool.ForestRequestPool;
import com.dtflys.forest.proxy.ProxyFactory;
import com.dtflys.forest.reflection.*;
import com.dtflys.forest.result.SSEResultHandler;
import com.dtflys.forest.retryer.BackOffRetryer;
import com.dtflys.forest.ssl.SSLKeyStore;
import com.dtflys.forest.utils.ForestCache;
import com.dtflys.forest.utils.ForestDataType;
import com.dtflys.forest.utils.RequestNameValue;
import com.dtflys.forest.utils.TimeUtils;

import java.io.Serializable;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

/**
 * global configuration
 * Forest全局配置管理类
 *
 * @author gongjun[dt_flys@hotmail.com]
 * @since 2016-03-24
 */
public class ForestConfiguration extends AbstractVariableScope<ForestConfiguration> implements VariableScope<ForestConfiguration>, Serializable {

    private static ForestLogger log = ForestLogger.getLogger(ForestConfiguration.class);

    private final static Map<String, ForestConfiguration> CONFIGURATION_CACHE = new ConcurrentHashMap<>();

    private final Map<Class<?>, ProxyFactory<?>> CLIENT_PROXY_FACTORY_CACHE = new ConcurrentHashMap<>();

    /**
     * 默认配置，再用户没有定义任何全局配置时使用该默认配置
     */
    private final static ForestConfiguration defaultConfiguration = configuration();

    /**
     * 请求接口的实例缓存，用于缓存请求接口的动态代理的实例
     */
    private Map<Class, Object> instanceCache = new ConcurrentHashMap<>();

    /**
     * 响应结果类型处理器的管理器
     * @since v1.8.0
     */
    private final ResultTypeHandlerManager resultTypeHandlerManager = new ResultTypeHandlerManager();

    private String id;

    /**
     * maximum number of conntections allowed
     */
    private Integer maxConnections;

    /**
     * maximum number of connections allowed per route
     */
    private Integer maxRouteConnections;

    /**
     * 最大请求等待队列大小
     */
    private Integer maxRequestQueueSize;

    /**
     * 最大异步线程池大小
     */
    private Integer maxAsyncThreadSize;

    /**
     * 异步模式
     */
    private ForestAsyncMode asyncMode = ForestAsyncMode.PLATFORM;

    /**
     * 最大异步线程池队列大小
     */
    private Integer maxAsyncQueueSize;

    /**
     * 是否自动重定向开关
     */
    private boolean autoRedirection = true;

    /**
     * 全局的请求超时时间，单位为毫秒
     */
    private Integer timeout;

    /**
     * 全局的请求数据字符集
     */
    private String charset = "UTF-8";

    /**
     * 全局的请求连接超时时间，单位为毫秒
     */
    private Integer connectTimeout;

    /**
     * 全局的请求读取超时时间，单位为毫秒
     */
    private Integer readTimeout;

    /**
     * 全局的请求失败重试策略类
     */
    private Class retryer;

    /**
     * 全局的最大请求失败重试次数
     */
    private Integer maxRetryCount;

    /**
     * 全局的最大请求重试之间的时间间隔，单位为毫秒
     */
    private long maxRetryInterval;

    /**
     * 全局默认地址(主机名/域名/ip地址 + 端口号)
     */
    private ForestAddress baseAddress;

    /**
     * 全局默认的主机地址信息动态来源接口实现类
     */
    private Class<? extends AddressSource> baseAddressSourceClass;

    /**
     * 全局的单向HTTPS请求的SSL协议，默认为 TLSv1.2
     */
    private String sslProtocol;

    /**
     * 是否允许打印请求/响应日志
     */
    private boolean logEnabled = true;

    /**
     * 是否允许打印请求/响应日志
     */
    private boolean logRequest = true;

    /**
     * 是否允许打印请求头日志
     */
    private boolean logRequestHeaders = true;

    /**
     * 是否允许打印请求体日志
     */
    private boolean logRequestBody = true;

    /**
     * 是否允许打印响应状态日志
     */
    private boolean logResponseStatus = true;

    /**
     * 是否允许打印响应头日志
     */
    private boolean logResponseHeaders = false;

    /**
     * 是否允许打印响应内容日志
     */
    private boolean logResponseContent = false;

    /**
     * 日志处理器
     */
    private ForestLogHandler logHandler;

    /**
     * 日志处理器读写与延迟初始化互斥锁
     */
    private final transient Object logHandlerLock = new Object();

    /**
     * 可选的延迟日志处理器初始化回调（供 Spring/Boot/Solon 容器在依赖就绪后绑定）
     */
    private transient volatile Runnable logHandlerInitializer;

    /**
     * 配置实例级对象缓存（隔离需要 (ForestConfiguration) 构造参数的扩展点实例，随配置实例生命周期自然回收）
     */
    private final transient Map<Class<?>, Object> configBoundObjectCache = new ConcurrentHashMap<>();

    /**
     * 是否缓存请求接口实例
     */
    private boolean cacheEnabled = true;

    /**
     * HTTP后端
     */
    private volatile HttpBackend backend;

    /**
     * 后端客户端对象缓存最大空间大小
     */
    private Integer backendClientCacheMaxSize;


    /**
     * 后端客户端对象缓存过期时间
     */
    private Duration backendClientCacheExpireTime;

    /**
     * 后端客户端对象缓存
     */
    private volatile ForestCache<String, Object> backendClientCache;


    /**
     * HTTP后端名称
     * <p>现有后端包括：okhttp3 和 httpclient 两个</p>
     */
    private String backendName;

    /**
     * 全局默认请求参数列表
     */
    private List<RequestNameValue> defaultParameters;

    /**
     * 全局默认请求头信息
     */
    private List<RequestNameValue> defaultHeaders;

    /**
     * 异步线程池拒绝策略类型
     */
    private Class<? extends RejectedExecutionHandler> asyncRejectPolicyClass;


    /**
     * 全局请求成功条件回调函数类
     */
    private Class<? extends SuccessWhen> successWhenClass;

    /**
     * 全局重试条件回调函数
     */
    private Class<? extends RetryWhen> retryWhenClass;

    /**
     * 全局拦截器列表
     */
    private List<Class<? extends Interceptor>> interceptors;

    /**
     * 全局数据转换器表（支持空键查询与空值移除的并发安全 Map）
     */
    private volatile Map<ForestDataType, ForestConverter> converterMap = new NullSafeConverterMap();

    /**
     * 可选的延迟转换器初始化回调（供 Spring/Boot 容器在 @PostConstruct 等早期调用前按需绑定转换器）
     */
    private transient volatile Runnable converterInitializer;

    /**
     * 可选的延迟配置定制回调（供 Spring/Boot 容器在首次创建代理或请求前执行 ForestConfigurationCustomizer）
     */
    private transient volatile Runnable configurationCustomizerInitializer;

    /**
     * 框架初始化阶段由 JSONConverterSelector 自动选中的默认 JSON 转换器引用（任一显式覆写会清除此标记）
     */
    private transient volatile ForestJsonConverter autoSelectedJsonConverter;

    /**
     * 兼容历史 HashMap 空键/空值语义的并发安全转换器表：
     * - get(null) / containsKey(null) / remove(null) 安全返回 null / false，不抛 NPE；
     * - put(key, null) 转为 remove(key)，避免无 JSON 实现时 setJsonConverter(null) 在初始化阶段 NPE。
     */
    private static final class NullSafeConverterMap extends ConcurrentHashMap<ForestDataType, ForestConverter> {
        private static final long serialVersionUID = 1L;

        @Override
        public ForestConverter get(Object key) {
            return key == null ? null : super.get(key);
        }

        @Override
        public boolean containsKey(Object key) {
            return key != null && super.containsKey(key);
        }

        @Override
        public boolean containsValue(Object value) {
            return value != null && super.containsValue(value);
        }

        @Override
        public ForestConverter getOrDefault(Object key, ForestConverter defaultValue) {
            return key == null ? defaultValue : super.getOrDefault(key, defaultValue);
        }

        @Override
        public ForestConverter put(ForestDataType key, ForestConverter value) {
            if (key == null) {
                return null;
            }
            if (value == null) {
                return super.remove(key);
            }
            return super.put(key, value);
        }

        @Override
        public ForestConverter remove(Object key) {
            return key == null ? null : super.remove(key);
        }

        @Override
        public boolean remove(Object key, Object value) {
            return key != null && value != null && super.remove(key, value);
        }

        @Override
        public void putAll(Map<? extends ForestDataType, ? extends ForestConverter> m) {
            if (m == null) {
                return;
            }
            for (Map.Entry<? extends ForestDataType, ? extends ForestConverter> entry : m.entrySet()) {
                put(entry.getKey(), entry.getValue());
            }
        }
    }

    /**
     * 全局JSON数据转换器选择器
     */
    private JSONConverterSelector jsonConverterSelector;

    /**
     * Forest对象实例化工厂
     */
    private ForestObjectFactory forestObjectFactory;

    /**
     * 拦截器工厂
     */
    private InterceptorFactory interceptorFactory;

    /**
     * Properties配置属性
     */
    private ForestProperties properties;

    /**
     * HTTP后端选择器
     */
    private HttpBackendSelector httpBackendSelector = new HttpBackendSelector();

    /**
     * 全局过滤器注册表
     */
    private Map<String, Class> filterRegisterMap = new HashMap<>();


    /**
     * SSL的Key Store集合
     */
    private Map<String, SSLKeyStore> sslKeyStores = new HashMap<>();

    /**
     * 是否允许 Cookie 自动存取
     */
    private boolean autoCookieSaveAndLoadEnabled = false;

    /**
     * Cookie 的最大自动存储大小
     */
    private int cookiesStorageMaxSize = 2048;

    /**
     * 全局 Cookie 存储器
     */
    private volatile ForestCookieStorage cookieStorage;

    /**
     * Forest请求池
     */
    private volatile ForestRequestPool pool;

    /**
     * ForestConfiguration类内部锁
     */
    private final Lock lock = new ReentrantLock();

    /**
     * Forest异步请求线程池
     *
     * @since 1.5.29
     */
    volatile ThreadPoolExecutor asyncPool;



    /**
     * Forest异步请求线程池同步锁
     */
    final Object ASYNC_POOL_LOCK = new Object();


    private ForestConfiguration() {
        super(null);
    }


    public static ForestConfiguration getDefaultConfiguration() {
        return defaultConfiguration;
    }

    /**
     * 实例化ForestConfiguration对象，并初始化默认值
     *
     * @return 新创建的ForestConfiguration实例
     */
    public static ForestConfiguration configuration() {
        return configuration("forestConfiguration");
    }

    /**
     * 实例化ForestConfiguration对象，并初始化默认值
     *
     * @param id 配置ID
     * @return 新创建的ForestConfiguration实例
     */
    public static ForestConfiguration configuration(final String id) {
        return CONFIGURATION_CACHE.computeIfAbsent(id, key ->
                createConfiguration().setId(key));
    }

    /**
     * 绕过缓存创建全新 ForestConfiguration 实例并注册到配置表，
     * 供 Spring Boot 在同 JVM 多 ApplicationContext 场景下保持各上下文配置独立。
     *
     * @param id 配置ID
     * @return 新创建的 ForestConfiguration 实例
     */
    public static ForestConfiguration createNewConfiguration(final String id) {
        final ForestConfiguration configuration = createConfiguration();
        configuration.setId(id);
        CONFIGURATION_CACHE.put(id, configuration);
        return configuration;
    }


    public static ForestConfiguration createConfiguration() {
        final ForestConfiguration configuration = new ForestConfiguration();
        configuration.setId("forestConfiguration" + configuration.hashCode());
        configuration.setJsonConverterSelector(new JSONConverterSelector());
        final ForestProtobufConverterManager protobufConverterFactory = ForestProtobufConverterManager.getInstance();
        configuration.setProtobufConverter(protobufConverterFactory.getForestProtobufConverter());
        ServiceLoader.load(ForestXmlConverter.class).forEach(configuration::setXmlConverter);
        configuration.setTextConverter(new DefaultTextConverter());
        DefaultAutoConverter autoConverter = new DefaultAutoConverter(configuration);
        final Map<ForestDataType, ForestConverter> converterMap = configuration.getConverterMap();
        converterMap.put(ForestDataType.AUTO, autoConverter);
        converterMap.put(ForestDataType.BINARY, new DefaultBinaryConverter(autoConverter));
        converterMap.put(ForestDataType.FORM, new DefaultFormConvertor(configuration));
        setupJSONConverter(configuration);
        configuration.setBackendClientCacheMaxSize(128);
        configuration.setTimeout(3000);
        configuration.setMaxConnections(500);
        configuration.setMaxRouteConnections(500);
        configuration.setRetryer(BackOffRetryer.class);
        configuration.setMaxRetryCount(0);
        configuration.setMaxRetryInterval(0);
        configuration.registerFilter("json", JSONFilter.class);
        configuration.registerFilter("xml", XmlFilter.class);
        configuration.registerFilter("encode", EncodeFilter.class);
        configuration.registerFilter("encodeUserInfo", EncodeUserInfoFilter.class);
        configuration.registerFilter("encodePath", EncodePathFilter.class);
        configuration.registerFilter("encodeQuery", EncodeQueryFilter.class);
        configuration.registerFilter("encodeForm", EncodeFormFilter.class);

        configuration.setLogHandler(new DefaultLogHandler());

        ServiceLoader.load(ResultTypeHandler.class).forEach(configuration::registerResultTypeHandler);

        return configuration;
    }

    /**
     * 获取所有定义过的 Forest 配置信息
     *
     * @return Forest 配置信息列表
     */
    public List<ForestConfiguration> allConfigurations() {
        return CONFIGURATION_CACHE.values().stream().collect(Collectors.toList());
    }


    /**
     * 获取请求接口实例缓存，返回的缓存对象集合用于缓存请求接口的动态代理的实例
     *
     * @return 缓存对象集合
     */
    public Map<Class, Object> getInstanceCache() {
        return instanceCache;
    }

    /**
     * 获取响应结果类型处理器的管理器
     * 
     * @return 响应结果类型处理器的管理器
     * @since v1.8.0
     */
    public ResultTypeHandlerManager getResultTypeHandlerManager() {
        return resultTypeHandlerManager;
    }
    

    /**
     * 注册响应结果类型处理器
     * 
     * @param resultTypeHandler 响应结果类型处理器
     * @return 当前ForestConfiguration实例
     * @since v1.8.0
     */
    public ForestConfiguration registerResultTypeHandler(ResultTypeHandler resultTypeHandler) {
        this.resultTypeHandlerManager.registerHandler(resultTypeHandler);
        return this;
    }
    

    /**
     * 配置HTTP后端
     *
     * @return 当前ForestConfiguration实例
     */
    private ForestConfiguration setupBackend() {
        setBackend(httpBackendSelector.select(this));
        return this;
    }

    /**
     * 获取Forest后端框架选择器
     *
     * @return Forest后端框架选择器
     */
    public HttpBackendSelector getBackendSelector() {
        return httpBackendSelector;
    }

    /**
     * 根据后端名称获取Forest后端对象
     * 
     * @param backendName 后端名称 
     * @return Forest后端对象
     * @since v1.7.1
     */
    public HttpBackend backend(String backendName) {
        return getBackendSelector().select(backendName, this);
    }

    /**
     * 设置HTTP后端
     *
     * @param backend HTTP后端对象
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setBackend(HttpBackend backend) {
        if (backend != null) {
            backend.init(this);
        }
        this.backend = backend;
        return this;
    }

    /**
     * 设置HTTP后端名称
     *
     * @param backendName HTTP后端名称
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setBackendName(String backendName) {
        this.backendName = backendName;
        return this;
    }

    /**
     * 获取HTTP后端名称
     *
     * @return HTTP后端名称
     */
    public String getBackendName() {
        if (backend != null) {
            return backend.getName();
        }
        return backendName;
    }

    /**
     * 获取当前HTTP后端
     *
     * @return 当前HTTP后端
     */
    public HttpBackend getBackend() {
        if (backend == null) {
            lock.lock();
            try {
                if (backend == null) {
                    setupBackend();
                }
            } finally {
                lock.unlock();
            }
        }
        return backend;
    }

    /**
     * 获取所有已创建的Forest后端框架
     *
     * @return Map实例，Key: 后端框架名称, Value: {@link HttpBackend}接口实例
     */
    public Map<String, HttpBackend> getAllCreatedBackends() {
        return httpBackendSelector.getAllCreatedBackends();
    }

    /**
     * 获取后端客户端对象缓存最大空间大小
     *
     * @return 后端客户端对象缓存最大空间大小
     * @since 1.5.34
     */
    public Integer getBackendClientCacheMaxSize() {
        return backendClientCacheMaxSize;
    }


    /**
     * 设置后端客户端对象缓存最大空间大小
     *
     * @param backendClientCacheMaxSize 后端客户端对象缓存最大空间大小
     * @return 当前ForestConfiguration实例
     * @since 1.5.34
     */
    public ForestConfiguration setBackendClientCacheMaxSize(Integer backendClientCacheMaxSize) {
        this.backendClientCacheMaxSize = backendClientCacheMaxSize;
        return this;
    }

    /**
     * 获取后端客户端对象缓存过期时间
     *
     * @return 后端客户端对象缓存过期时间
     * @since 1.5.35
     */
    public Duration getBackendClientCacheExpireTime() {
        return backendClientCacheExpireTime;
    }

    /**
     * 设置获取后端客户端对象缓存过期时间
     *
     * @param backendClientCacheExpireTime 后端客户端对象缓存过期时间
     * @return 当前ForestConfiguration实例
     * @since 1.5.35
     */
    public ForestConfiguration setBackendClientCacheExpireTime(Duration backendClientCacheExpireTime) {
        this.backendClientCacheExpireTime = backendClientCacheExpireTime;
        return this;
    }

    /**
     * 获取Forest对象实例化工厂
     *
     * @return Forest对象实例化工厂对象
     */
    public ForestObjectFactory getForestObjectFactory() {
        if (forestObjectFactory == null) {
            lock.lock();
            try {
                if (forestObjectFactory == null) {
                    forestObjectFactory = new DefaultObjectFactory();
                }
            } finally {
                lock.unlock();
            }
        }
        return forestObjectFactory;
    }

    /**
     * 获取Forest接口对象
     * <p>适用于Forest相关接口(非请求客户端接口)和回调函数的工厂接口
     * <p>当这些类没有实例的情况下，会先实例化并缓存下来，以后再取会通过缓存获取对象
     *
     * @param clazz Forest对象接口类
     * @param <T>   Forest对象接口类泛型
     * @return Forest对象实例
     */
    public <T> T getForestObject(Class<T> clazz) {
        return getForestObject(clazz, true);
    }


    /**
     * 获取Forest接口对象
     * <p>适用于Forest相关接口(非请求客户端接口)和回调函数的工厂接口
     * <p>当这些类没有实例的情况下，会先实例化并缓存下来，以后再取会通过缓存获取对象
     *
     * @param clazz Forest对象接口类
     * @param singleton 是否为单例，单例：通过缓存获取实例（一个类只对应一个实例），非单例：每次获取都创建一个实例
     * @param <T> Forest对象接口类泛型
     * @return Forest对象实例
     */
    @SuppressWarnings("unchecked")
    public <T> T getForestObject(Class<T> clazz, boolean singleton) {
        if (singleton) {
            return getForestObjectFactory().getObject(clazz, this);
        }
        try {
            final Constructor<T> constructor = clazz.getDeclaredConstructor();
            constructor.setAccessible(true);
            return constructor.newInstance();
        } catch (NoSuchMethodException noArgMissing) {
            return DefaultObjectFactory.instantiateWithConfiguration(clazz, this, false);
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
     * 获取当前配置实例专属的对象缓存（供带 {@link ForestConfiguration} 构造参数的实例隔离缓存使用）
     *
     * @return 配置级对象缓存 Map
     */
    public Map<Class<?>, Object> getConfigBoundObjectCache() {
        return configBoundObjectCache;
    }



    /**
     * 设置Forest对象实例化工厂
     *
     * @param forestObjectFactory Forest对象实例化工厂对象
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setForestObjectFactory(ForestObjectFactory forestObjectFactory) {
        this.forestObjectFactory = forestObjectFactory;
        return this;
    }

    /**
     * 获取拦截器工厂
     *
     * @return 拦截器工厂
     */
    public InterceptorFactory getInterceptorFactory() {
        if (interceptorFactory == null) {
            lock.lock();
            try {
                if (interceptorFactory == null) {
                    interceptorFactory = new DefaultInterceptorFactory();
                }
            } finally {
                lock.unlock();
            }
        }
        return interceptorFactory;
    }

    /**
     * 设置拦截器工厂
     *
     * @param interceptorFactory 拦截器工厂
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setInterceptorFactory(InterceptorFactory interceptorFactory) {
        this.interceptorFactory = interceptorFactory;
        return this;
    }

    /**
     * 获取Properties配置属性
     *
     * @return {@link ForestProperties}类实例
     */
    public ForestProperties getProperties() {
        if (properties == null) {
            lock.lock();
            try {
                if (properties == null) {
                    properties = new ForestProperties();
                }
            } finally {
                lock.unlock();
            }
        }
        return properties;
    }

    /**
     * 设置Properties配置属性
     *
     * @param properties {@link ForestProperties}类实例
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setProperties(ForestProperties properties) {
        this.properties = properties;
        return this;
    }

    /**
     * 设置HTTP后端选择器
     *
     * @param httpBackendSelector HTTP后端选择器
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setHttpBackendSelector(HttpBackendSelector httpBackendSelector) {
        this.httpBackendSelector = httpBackendSelector;
        return this;
    }

    /**
     * 配置JSON数据转换器
     *
     * @param configuration 全局配置对象
     */
    private static void setupJSONConverter(ForestConfiguration configuration) {
        final ForestJsonConverter selected = configuration.jsonConverterSelector != null
                ? configuration.jsonConverterSelector.select()
                : null;
        configuration.putConverterDirect(ForestDataType.JSON, selected);
        configuration.autoSelectedJsonConverter = selected;
    }

    /**
     * 获取全局配置ID
     *
     * @return 全局配置ID
     */
    public String getId() {
        return id;
    }

    /**
     * 设置全局配置ID
     *
     * @param id 全局配置ID
     * @return 当前ForestConfiguration实例
     */
    private ForestConfiguration setId(String id) {
        this.id = id;
        return this;
    }

    /**
     * 获取全局的最大连接数
     *
     * @return 最大连接数
     */
    public Integer getMaxConnections() {
        return maxConnections;
    }

    /**
     * 设置全局的最大连接数
     *
     * @param maxConnections 全局的最大连接数
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setMaxConnections(Integer maxConnections) {
        this.maxConnections = maxConnections;
        return this;
    }

    /**
     * 获取全局的最大请求路径连接数
     *
     * @return 最大请求路径连接数
     */
    public Integer getMaxRouteConnections() {
        return maxRouteConnections;
    }

    /**
     * 设置全局的最大请求路径连接数
     *
     * @param maxRouteConnections 最大请求路径连接数
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setMaxRouteConnections(Integer maxRouteConnections) {
        this.maxRouteConnections = maxRouteConnections;
        return this;
    }

    /**
     * 获取全局的最大请求等待队列大小
     *
     * @return 最大请求等待队列大小
     * @author dt_flys@hotmail.com
     * @since 1.5.22
     */
    public Integer getMaxRequestQueueSize() {
        return maxRequestQueueSize;
    }

    /**
     * 设置全局的最大请求等待队列大小
     *
     * @param maxRequestQueueSize 最大请求等待队列大小
     * @return 当前ForestConfiguration实例
     * @author dt_flys@hotmail.com
     * @since 1.5.22
     */
    public ForestConfiguration setMaxRequestQueueSize(Integer maxRequestQueueSize) {
        this.maxRequestQueueSize = maxRequestQueueSize;
        return this;
    }

    /**
     * 获取最大异步线程池大小
     *
     * @return 最大异步线程池大小
     */
    public Integer getMaxAsyncThreadSize() {
        return maxAsyncThreadSize;
    }

    /**
     * 设置最大异步线程池大小
     *
     * @param maxAsyncThreadSize 最大异步线程池大小
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setMaxAsyncThreadSize(Integer maxAsyncThreadSize) {
        this.maxAsyncThreadSize = maxAsyncThreadSize;
        return this;
    }

    /**
     * 获取异步模式
     *
     * @return {@link ForestAsyncMode}枚举实例
     * @since 1.5.27
     */
    public ForestAsyncMode getAsyncMode() {
        return asyncMode;
    }

    /**
     * 设置异步模式
     *
     * @param asyncMode 异步模式 - {@link ForestAsyncMode}枚举实例
     * @return 当前ForestConfiguration实例
     * @since 1.5.27
     */
    public ForestConfiguration setAsyncMode(ForestAsyncMode asyncMode) {
        this.asyncMode = asyncMode;
        return this;
    }

    /**
     * 获取最大异步线程池队列大小
     *
     * @return 最大异步线程池队列大小
     * @author dt_flys@hotmail.com
     * @since 1.5.22
     */
    public Integer getMaxAsyncQueueSize() {
        return maxAsyncQueueSize;
    }

    /**
     * 设置最大异步线程池队列大小
     *
     * @param maxAsyncQueueSize 最大异步线程池队列大小
     * @return 当前ForestConfiguration实例
     * @author dt_flys@hotmail.com
     * @since 1.5.22
     */
    public ForestConfiguration setMaxAsyncQueueSize(Integer maxAsyncQueueSize) {
        this.maxAsyncQueueSize = maxAsyncQueueSize;
        return this;
    }

    /**
     * 是否自动重定向开关
     *
     * @return {@code true}: 打开, {@code false}: 禁止
     */
    public boolean isAutoRedirection() {
        return autoRedirection;
    }

    /**
     * /**
     * 设置是否打开自动重定向
     *
     * @param autoRedirection {@code true}: 打开, {@code false}: 禁止
     * @return {@link ForestRequest}类实例
     */
    public ForestConfiguration setAutoRedirection(boolean autoRedirection) {
        this.autoRedirection = autoRedirection;
        return this;
    }

    /**
     * 获取全局的请求超时时间，单位为毫秒
     *
     * @return 请求超时时间，单位为毫秒
     */
    @Deprecated
    public Integer getTimeout() {
        return timeout;
    }

    /**
     * 设置全局的请求超时时间，单位为毫秒
     *
     * @param timeout 请求超时时间，单位为毫秒
     * @return 当前ForestConfiguration实例
     */
    @Deprecated
    public ForestConfiguration setTimeout(Integer timeout) {
        this.timeout = timeout;
        return this;
    }

    /**
     * 获取全局的请求数据字符集
     *
     * @return 字符集名称
     */
    public String getCharset() {
        return charset;
    }

    /**
     * 设置全局的请求数据字符集
     *
     * @param charset 字符集名称
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setCharset(String charset) {
        this.charset = charset;
        return this;
    }

    /**
     * 获取全局的请求连接超时时间，单位为毫秒
     *
     * @return 连接超时时间，单位为毫秒
     */
    public Integer getConnectTimeout() {
        return connectTimeout;
    }

    /**
     * 设置全局的请求连接超时时间，单位为毫秒
     *
     * @param connectTimeout 连接超时时间，单位为毫秒
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setConnectTimeout(Integer connectTimeout) {
        this.connectTimeout = connectTimeout;
        return this;
    }

    /**
     * 设置全局的请求连接超时时间
     *
     * @param connectTimeout 连接超时时间, 整数
     * @param timeUnit       时间单位
     * @return 当前ForestConfiguration实例
     * @since 1.5.6
     */
    public ForestConfiguration setConnectTimeout(int connectTimeout, TimeUnit timeUnit) {
        this.connectTimeout = TimeUtils.toMillis(connectTimeout, timeUnit);
        return this;
    }

    /**
     * 设置全局的请求连接超时时间
     *
     * @param connectTimeout 连接超时时间, {@link Duration}对象
     * @return 当前ForestConfiguration实例
     * @since 1.5.6
     */
    public ForestConfiguration setConnectTimeout(Duration connectTimeout) {
        this.connectTimeout = TimeUtils.toMillis("global connect timeout", connectTimeout);
        return this;
    }


    /**
     * 获取全局的请求读取超时时间，单位为毫秒
     *
     * @return 读取超时时间
     * @since 1.5.6
     */
    public Integer getReadTimeout() {
        return readTimeout;
    }

    /**
     * 设置全局的请求读取超时时间，单位为毫秒
     *
     * @param readTimeout 读取超时时间，单位为毫秒
     * @return 当前ForestConfiguration实例
     * @since 1.5.6
     */
    public ForestConfiguration setReadTimeout(Integer readTimeout) {
        this.readTimeout = readTimeout;
        return this;
    }

    /**
     * 设置全局的请求读取超时时间
     *
     * @param readTimeout 读取超时时间
     * @param timeUnit    时间单位
     * @return 当前ForestConfiguration实例
     * @since 1.5.6
     */
    public ForestConfiguration setReadTimeout(int readTimeout, TimeUnit timeUnit) {
        this.readTimeout = TimeUtils.toMillis(readTimeout, timeUnit);
        return this;
    }

    /**
     * 设置全局的请求读取超时时间
     *
     * @param readTimeout 读取超时时间, {@link Duration}
     * @return 当前ForestConfiguration实例
     * @since 1.5.6
     */
    public ForestConfiguration setReadTimeout(Duration readTimeout) {
        this.readTimeout = TimeUtils.toMillis("global read timeout", readTimeout);
        return this;
    }


    /**
     * 获取全局的请求失败重试策略类
     *
     * @return 重试策略类
     */
    public Class getRetryer() {
        return retryer;
    }

    /**
     * 设置全局的请求失败重试策略类
     *
     * @param retryer 重试策略类
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setRetryer(Class retryer) {
        this.retryer = retryer;
        return this;
    }

    /**
     * 获取全局的最大请求失败重试次数
     *
     * @return 重试次数
     */
    @Deprecated
    public Integer getRetryCount() {
        return maxRetryCount;
    }

    /**
     * 设置全局的最大请求失败重试次数
     *
     * @param retryCount 重试次数
     * @return 当前ForestConfiguration实例
     */
    @Deprecated
    public ForestConfiguration setRetryCount(Integer retryCount) {
        this.maxRetryCount = retryCount;
        return this;
    }

    /**
     * 获取全局的最大请求失败重试次数
     *
     * @return 重试次数
     */
    public Integer getMaxRetryCount() {
        return maxRetryCount;
    }


    /**
     * 设置全局的最大请求失败重试次数
     *
     * @param maxRetryCount 最大重试次数
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setMaxRetryCount(Integer maxRetryCount) {
        this.maxRetryCount = maxRetryCount;
        return this;
    }


    /**
     * 获取全局的最大请求重试之间的时间间隔，单位为毫秒
     *
     * @return 最大请求重试之间的时间间隔
     */
    public long getMaxRetryInterval() {
        return maxRetryInterval;
    }

    /**
     * 设置全局的最大请求重试之间的时间间隔，单位为毫秒
     *
     * @param maxRetryInterval 最大请求重试之间的时间间隔
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setMaxRetryInterval(long maxRetryInterval) {
        this.maxRetryInterval = maxRetryInterval;
        return this;
    }

    /**
     * 获取全局默认地址(主机名/域名/ip地址 + 端口号)
     *
     * @return 全局默认地址 {@link ForestAddress}对象
     */
    public ForestAddress getBaseAddress() {
        return baseAddress;
    }

    /**
     * 设置全局默认地址(主机名/域名/ip地址 + 端口号)
     *
     * @param baseAddress 全局默认地址 {@link ForestAddress}对象
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setBaseAddress(ForestAddress baseAddress) {
        this.baseAddress = baseAddress;
        return this;
    }

    /**
     * 设置全局地址的HTTP协议头
     *
     * @param scheme HTTP 协议头
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setBaseAddressScheme(String scheme) {
        if (baseAddress == null) {
            baseAddress = new ForestAddress(scheme, null, null);
        } else {
            baseAddress = new ForestAddress(scheme, baseAddress.getHost(), baseAddress.getPort());
        }
        return this;
    }


    /**
     * 设置全局地址的 host
     *
     * @param host 全局地址的主机名/ip地址
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setBaseAddressHost(String host) {
        if (baseAddress == null) {
            baseAddress = new ForestAddress(host, null);
        } else {
            baseAddress = new ForestAddress(baseAddress.getScheme(), host, baseAddress.getPort());
        }
        return this;
    }

    /**
     * 设置全局地址的 port
     *
     * @param port 全局地址的端口号
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setBaseAddressPort(Integer port) {
        if (port == null) {
            return this;
        }
        if (baseAddress == null) {
            baseAddress = new ForestAddress(null, port);
        } else {
            baseAddress = new ForestAddress(baseAddress.getScheme(), baseAddress.getHost(), port);
        }
        return this;
    }


    /**
     * 获取全局默认的主机地址信息动态来源
     *
     * @return {@link AddressSource}接口实例
     */
    public AddressSource getBaseAddressSource() {
        if (baseAddressSourceClass == null) {
            return null;
        }
        return getForestObjectFactory().getObject(baseAddressSourceClass, this);
    }

    /**
     * 设置全局默认的主机地址信息动态来源接口实现类
     *
     * @param baseAddressSourceClass {@link AddressSource}接口实现类
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setBaseAddressSourceClass(Class<? extends AddressSource> baseAddressSourceClass) {
        this.baseAddressSourceClass = baseAddressSourceClass;
        return this;
    }

    /**
     * 获取全局的单向HTTPS请求的SSL协议，默认为 TLSv1.2
     *
     * @return SSL协议名称
     */
    public String getSslProtocol() {
        return sslProtocol;
    }

    /**
     * 设置全局的单向HTTPS请求的SSL协议
     *
     * @param sslProtocol SSL协议名称
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setSslProtocol(String sslProtocol) {
        this.sslProtocol = sslProtocol;
        return this;
    }

    /**
     * 是否允许打印请求日志
     *
     * @return 允许为 {@code true} , 否则为 {@code false}
     */
    public boolean isLogEnabled() {
        return logEnabled;
    }

    /**
     * 设置是否允许打印请求日志
     *
     * @param logEnabled 允许为 {@code true} , 否则为 {@code false}
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setLogEnabled(boolean logEnabled) {
        this.logEnabled = logEnabled;
        return this;
    }

    /**
     * 是否允许打印请求/响应日志
     *
     * @return 允许为 {@code true}, 否则为 {@code false}
     */
    public boolean isLogRequest() {
        return logRequest;
    }

    /**
     * 设置是否允许打印请求/响应日志
     *
     * @param logRequest 允许为 {@code true} , 否则为 {@code false}
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setLogRequest(boolean logRequest) {
        this.logRequest = logRequest;
        return this;
    }

    /**
     * 是否允许打印请求头日志
     *
     * @return 允许为 {@code true} , 否则为 {@code false}
     * @since 1.7.3
     */
    public boolean isLogRequestHeaders() {
        return logRequestHeaders;
    }

    /**
     * 设置是否允许打印请求头日志
     *
     * @param logRequestHeaders 允许为 {@code true} , 否则为 {@code false}
     * @since 1.7.3
     */
    public void setLogRequestHeaders(boolean logRequestHeaders) {
        this.logRequestHeaders = logRequestHeaders;
    }

    /**
     * 是否允许打印请求体日志
     *
     * @return 允许为 {@code true} , 否则为 {@code false}
     * @since 1.7.3
     */
    public boolean isLogRequestBody() {
        return logRequestBody;
    }

    /**
     * 设置是否允许打印请求体日志
     *
     * @param logRequestBody 允许为 {@code true} , 否则为 {@code false}
     * @since 1.7.3
     */
    public void setLogRequestBody(boolean logRequestBody) {
        this.logRequestBody = logRequestBody;
    }

    /**
     * 是否允许打印响应日志
     *
     * @return 允许为 {@code true}, 否则为 {@code false}
     */
    public boolean isLogResponseStatus() {
        return logResponseStatus;
    }

    /**
     * 设置是否允许打印响应日志
     *
     * @param logResponseStatus 允许为 {@code true}, 否则为 {@code false}
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setLogResponseStatus(boolean logResponseStatus) {
        this.logResponseStatus = logResponseStatus;
        return this;
    }

    /**
     * 是否允许打印响应头日志
     *
     * @return 允许为 {@code true}, 否则为 {@code false}
     */
    public boolean isLogResponseHeaders() {
        return logResponseHeaders;
    }

    /**
     * 设置是否允许打印响应头日志
     *
     * @param logResponseHeaders 允许为 {@code true}, 否则为 {@code false}
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setLogResponseHeaders(boolean logResponseHeaders) {
        this.logResponseHeaders = logResponseHeaders;
        return this;
    }

    /**
     * 是否允许打印响应日志
     *
     * @return 允许为 {@code true}, 否则为 {@code false}
     */
    public boolean isLogResponseContent() {
        return logResponseContent;
    }

    /**
     * 设置是否允许打印响应日志
     *
     * @param logResponseContent 允许为 {@code true}, 否则为 {@code false}
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setLogResponseContent(boolean logResponseContent) {
        this.logResponseContent = logResponseContent;
        return this;
    }

    /**
     * 获取日志处理器（若挂有容器延迟初始化回调，先尝试按需绑定）
     *
     * @return 日志处理器接口实例
     */
    public ForestLogHandler getLogHandler() {
        final Runnable initializer = this.logHandlerInitializer;
        if (initializer != null) {
            initializer.run();
        }
        return logHandler;
    }

    /**
     * 直接获取当前日志处理器（不触发延迟初始化回调），仅供容器监听器内部检查使用
     *
     * @return 日志处理器接口实例
     */
    public ForestLogHandler getLogHandlerDirect() {
        return logHandler;
    }

    /**
     * 获取延迟日志处理器初始化回调
     *
     * @return 初始化回调，未配置或已完成时为 {@code null}
     */
    public Runnable getLogHandlerInitializer() {
        return logHandlerInitializer;
    }

    /**
     * 设置延迟日志处理器初始化回调（传入 {@code null} 可解除引用防容器泄漏）
     *
     * @param logHandlerInitializer 延迟初始化回调
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setLogHandlerInitializer(Runnable logHandlerInitializer) {
        synchronized (logHandlerLock) {
            this.logHandlerInitializer = logHandlerInitializer;
        }
        return this;
    }

    /**
     * 在互斥锁内原子发布容器解析得到的日志处理器：
     * 仅当 {@link #logHandlerInitializer} 仍有效（未被显式 {@link #setLogHandler(ForestLogHandler)} 抢先覆写）时才更新并置空回调。
     *
     * @param resolvedHandler 容器解析出的日志处理器
     * @return 若成功发布返回 {@code true}；若已被用户编程式覆写而跳过返回 {@code false}
     */
    public boolean applyResolvedLogHandler(ForestLogHandler resolvedHandler) {
        synchronized (logHandlerLock) {
            if (this.logHandlerInitializer == null) {
                return false;
            }
            if (resolvedHandler != null) {
                this.logHandler = resolvedHandler;
            }
            this.logHandlerInitializer = null;
            return true;
        }
    }

    /**
     * 直接设置日志处理器（不改变 {@link #logHandlerInitializer} 状态），仅供内部使用
     *
     * @param logHandler 日志处理器接口实例
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setLogHandlerDirect(ForestLogHandler logHandler) {
        synchronized (logHandlerLock) {
            this.logHandler = logHandler;
        }
        return this;
    }

    /**
     * 设置日志处理器（传入非空处理器时同步清除延迟绑定回调，防止后续容器事件覆写用户编程式配置）
     *
     * @param logHandler 日志处理器接口实例
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setLogHandler(ForestLogHandler logHandler) {
        synchronized (logHandlerLock) {
            this.logHandler = logHandler;
            if (logHandler != null) {
                this.logHandlerInitializer = null;
            }
        }
        return this;
    }

    /**
     * 是否缓存请求接口实例
     *
     * @return 如果允许缓存实例为 {@code true}, 否则为 {@code false}
     */
    public boolean isCacheEnabled() {
        return cacheEnabled;
    }

    /**
     * 设置是否缓存请求接口实例
     *
     * @param cacheEnabled 如果允许缓存实例为 {@code true}, 否则为 {@code false}
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setCacheEnabled(boolean cacheEnabled) {
        this.cacheEnabled = cacheEnabled;
        return this;
    }

    /**
     * 获取全局默认请求参数列表
     *
     * @return {@link RequestNameValue} 对象列表
     */
    public List<RequestNameValue> getDefaultParameters() {
        return defaultParameters;
    }

    /**
     * 设置全局默认请求参数列表
     *
     * @param defaultParameters 请求参数列表
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setDefaultParameters(List<RequestNameValue> defaultParameters) {
        this.defaultParameters = defaultParameters;
        return this;
    }

    /**
     * 获取全局默认请求头信息列表
     *
     * @return {@link RequestNameValue} 对象列表
     */
    public List<RequestNameValue> getDefaultHeaders() {
        return defaultHeaders;
    }

    /**
     * 设置全局默认请求头信息列表
     *
     * @param defaultHeaders 请求头信息列表
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setDefaultHeaders(List<RequestNameValue> defaultHeaders) {
        this.defaultHeaders = defaultHeaders;
        return this;
    }

    public RejectedExecutionHandler getAsyncRejectPolicy() {
        if (asyncRejectPolicyClass == null) {
            return getForestObjectFactory().getObject(RejectedExecutionHandler.class, this);
        }
        return getForestObjectFactory().getObject(asyncRejectPolicyClass, this);
    }

    /**
     * 获取异步线程池拒绝策略类型
     *
     * @return Class实例
     */
    public Class<? extends RejectedExecutionHandler> getAsyncRejectPolicyClass() {
        return asyncRejectPolicyClass;
    }

    /**
     * 设置异步线程池拒绝策略类型
     *
     * @param asyncRejectPolicyClass Class实例
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setAsyncRejectPolicyClass(Class<? extends RejectedExecutionHandler> asyncRejectPolicyClass) {
        this.asyncRejectPolicyClass = asyncRejectPolicyClass;
        return this;
    }

    /**
     * 获取全局重试条件回调函数
     *
     * @return 重试条件回调函数 {@link RetryWhen} 实例
     */
    public RetryWhen getRetryWhen() {
        if (retryWhenClass == null) {
            return null;
        }
        return getForestObjectFactory().getObject(retryWhenClass, this);
    }

    /**
     * 设置全局重试条件回调函数
     *
     * @param retryWhenClass {@link RetryWhen}接口实现类
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setRetryWhenClass(Class<? extends RetryWhen> retryWhenClass) {
        this.retryWhenClass = retryWhenClass;
        return this;
    }

    /**
     * 获取全局请求成功条件回调函数
     *
     * @return {@link SuccessWhen}接口实例
     */
    public SuccessWhen getSuccessWhen() {
        if (successWhenClass == null) {
            return null;
        }
        return getForestObjectFactory().getObject(successWhenClass, this);
    }

    /**
     * 设置全局请求成功条件回调函数
     *
     * @param successWhenClass {@link SuccessWhen}接口实现类
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setSuccessWhenClass(Class<? extends SuccessWhen> successWhenClass) {
        this.successWhenClass = successWhenClass;
        return this;
    }

    /**
     * 获取全局拦截器列表
     *
     * @return {@link Class} 实例列表
     */
    public List<Class<? extends Interceptor>> getInterceptors() {
        return interceptors;
    }

    /**
     * 设置全局拦截器列表
     *
     * @param interceptors 全局拦截器列表
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setInterceptors(List<Class<? extends Interceptor>> interceptors) {
        this.interceptors = interceptors;
        return this;
    }

    /**
     * 设置全局JSON数据转换器
     *
     * @param converter JSON数据转换器
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setJsonConverter(ForestJsonConverter converter) {
        this.autoSelectedJsonConverter = null;
        putConverterDirect(ForestDataType.JSON, converter);
        return this;
    }

    /**
     * 获取当前全局JSON数据转换器
     *
     * @return JSON数据转换器
     */
    public ForestJsonConverter getJsonConverter() {
        ForestJsonConverter jsonConverter = (ForestJsonConverter) getConverterMap().get(ForestDataType.JSON);
        if (jsonConverter == null) {
            throw new ForestRuntimeException("JSON converter cannot be found. Please check your classpath if there is the JSON framework, eg. Jackson (>= 2.9.10), Gson or Fastjson (>= 1.2.48), in the dependencies of your project.");
        }
        checkDefaultJsonConverterMultiImplWarning();
        return jsonConverter;
    }

    /**
     * 设置全局XML数据转换器
     *
     * @param converter XML数据转换器
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setXmlConverter(ForestXmlConverter converter) {
        putConverterDirect(ForestDataType.XML, converter);
        return this;
    }

    /**
     * 获取当前全局XML数据转换器
     *
     * @return XML数据转换器
     */
    public ForestXmlConverter getXmlConverter() {
        return (ForestXmlConverter) getConverterMap().get(ForestDataType.XML);
    }

    /**
     * 设置全局XML数据转换器
     *
     * @param converter XML数据转换器
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setProtobufConverter(ForestProtobufConverter converter) {
        putConverterDirect(ForestDataType.PROTOBUF, converter);
        return this;
    }

    /**
     * 获取当前全局XML数据转换器
     *
     * @return XML数据转换器
     */
    public ForestProtobufConverter getProtobufConverter() {
        ForestProtobufConverter converter = (ForestProtobufConverter) getConverterMap().get(ForestDataType.PROTOBUF);
        if (converter == null) {
            throw new ForestRuntimeException("Protobuf converter cannot be found. Please check your classpath if there is the Protobuf framework in the dependencies of your project.");
        }

        return converter;
    }


    /**
     * 设置全局文本数据转换器
     *
     * @return 当前ForestConfiguration实例
     */
    private ForestConfiguration setTextConverter(ForestConverter converter) {
        putConverterDirect(ForestDataType.TEXT, converter);
        return this;
    }

    /**
     * 获取全局文本数据转换器
     *
     * @return 当前ForestConfiguration实例
     */
    private ForestConverter getTextConverter() {
        return getConverterMap().get(ForestDataType.TEXT);
    }


    /**
     * 根据请求接口类创建并获取请求接口的动态代理工厂
     *
     * @param clazz 请求接口类
     * @param <T>   请求接口类泛型
     * @return 动态代理工厂
     */
    public <T> ProxyFactory<T> getProxyFactory(Class<T> clazz) {
        ensureConfigurationCustomized();
        return (ProxyFactory<T>) CLIENT_PROXY_FACTORY_CACHE
                .computeIfAbsent(clazz, cls -> new ProxyFactory<T>(this, (Class<T>) cls));
    }


    /**
     * 设置全局变量
     *
     * @param name  变量名
     * @param value 变量值
     * @return 当前ForestConfiguration实例
     */
    @Deprecated
    public ForestConfiguration setVariableValue(String name, Object value) {
        return setVariable(name, value);
    }

    /**
     * 设置全局变量
     *
     * @param name  变量名
     * @param value 变量值
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setVariable(String name, Object value) {
        if (value instanceof ForestVariable) {
            this.variables.put(name, (ForestVariable) value);
        } else if (value instanceof CharSequence) {
            final MappingTemplate mappingTemplate = MappingTemplate.createVariableTemplate(
                    name, this, String.valueOf(value));
            final TemplateVariable templateVariable = new TemplateVariable(mappingTemplate);
            variables.put(name, templateVariable);
        } else {
            this.variables.put(name, new BasicVariable(value));
        }
        return this;
    }


    /**
     * 设置全局变量
     *
     * @param name  变量名
     * @param value {@link ForestArgumentsVariable}类型变量值
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setVariable(String name, ForestVariable value) {
        if (value == null) {
            this.variables.put(name, new BasicVariable(null));
        } else {
            this.variables.put(name, value);
        }
        return this;
    }


    /**
     * 设置全局变量
     *
     * @param name  变量名
     * @param value {@link ForestArgumentsVariable}类型变量值
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setVariable(String name, ForestArgumentsVariable value) {
        if (value == null) {
            this.variables.put(name, new BasicVariable(null));
        } else {
            this.variables.put(name, value);
        }
        return this;
    }

    public ForestConfiguration removeVariable(String name) {
        this.variables.remove(name);
        return this;
    }

    /**
     * 设置全局变量
     *
     * @param name  变量名
     * @param value {@link ForestMethodVariable}类型变量值
     * @return 当前ForestConfiguration实例
     * @deprecated 请求使用 setVariable(String name, ForestVariable variable)
     */
    @Deprecated
    public ForestConfiguration setVariableValue(String name, ForestMethodVariable value) {
        this.variables.put(name, value);
        return this;
    }

    /**
     * 根据变量名获取全局变量值
     *
     * @param name 变量名
     * @return 变量值
     */
    public Object getVariableValue(String name) {
        return getVariableValueFromMethodOrRequest(name, null, null);
    }

    @Override
    public <R> R getVariableValue(String name, Class<R> clazz) {
        return getVariableValue(name, null, clazz);
    }


    public Object getVariableValue(String name, ForestRequest request) {
        ForestVariable variable = this.variables.get(name);
        if (variable != null) {
            return variable.getValue(request);
        }
        return getVariableValueFromMethodOrRequest(name, null, request);
    }

    @Override
    public <R> R getVariableValue(String name, ForestRequest request, Class<R> clazz) {
        Object value = getVariableValueFromMethodOrRequest(name, null, request);
        if (value == null) {
            return null;
        }
        return clazz.cast(value);
    }


    private Object getVariableValueFromMethodOrRequest(String name, ForestMethod method, ForestRequest request) {
        ForestVariable variable = this.variables.get(name);
        if (variable != null) {
            if (variable instanceof BasicVariable) {
                return ((BasicVariable) variable).getValue();
            }
            if (variable instanceof ForestMethodVariable) {
                return ((ForestMethodVariable) variable).getValue(method);
            }
            if (variable instanceof TemplateVariable) {
                return ((TemplateVariable) variable).getValue(method == null ? this : method);
            }
            return variable.getValue(request);
        }
        return null;
    }


    public Object getVariableValue(String name, ForestMethod method) {
        return getVariableValueFromMethodOrRequest(name, method, null);
    }

    @Override
    public ForestVariable getVariable(String name) {
        return variables.get(name);
    }

    @Override
    public ForestConfiguration getConfiguration() {
        return this;
    }

    /**
     * 判断变量是否已定义
     *
     * @param name 变量名
     * @return {@code true}: 已定义, {@code false}: 未定义
     */
    public boolean isVariableDefined(String name) {
        return getVariables().containsKey(name);
    }

    /**
     * 获取全局SSL的Key Store表
     *
     * @return SSL的Key Store表
     */
    public Map<String, SSLKeyStore> getSslKeyStores() {
        return sslKeyStores;
    }

    /**
     * 设置全局SSL的Key Store表
     *
     * @param sslKeyStores SSL的Key Store表
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setSslKeyStores(Map<String, SSLKeyStore> sslKeyStores) {
        this.sslKeyStores = sslKeyStores;
        return this;
    }

    /**
     * 是否允许 Cookie 自动存取
     * 
     * @return {@code true}: 允许自动存取, {@code false}: 不允许
     * @since 1.7.0
     */
    public boolean isAutoCookieSaveAndLoadEnabled() {
        return autoCookieSaveAndLoadEnabled;
    }

    /**
     * 设置是否允许 Cookie 自动存取
     * 
     * @param autoCookieSaveAndLoadEnabled {@code true}: 允许自动存取, {@code false}: 不允许
     * @return 当前ForestConfiguration实例
     * @since 1.7.0
     */
    public ForestConfiguration setAutoCookieSaveAndLoadEnabled(boolean autoCookieSaveAndLoadEnabled) {
        this.autoCookieSaveAndLoadEnabled = autoCookieSaveAndLoadEnabled;
        return this;
    }

    /**
     * 获取 Cookie 的最大自动存储大小
     * 
     * @return Cookie 的最大自动存储大小
     * @since 1.7.0
     */
    public int getCookiesStorageMaxSize() {
        return cookiesStorageMaxSize;
    }

    /**
     * 设置 Cookie 的最大自动存储大小
     * 
     * @param cookiesStorageMaxSize Cookie 的最大自动存储大小
     * @return 当前ForestConfiguration实例
     * @since 1.7.0
     */
    public ForestConfiguration setCookiesStorageMaxSize(int cookiesStorageMaxSize) {
        this.cookiesStorageMaxSize = cookiesStorageMaxSize;
        return this;
    }

    /**
     * 获取全局 Cookie 存储器
     * 
     * @return Cookie 存储器对象
     * @since 1.7.0
     */
    public ForestCookieStorage getCookieStorage() {
        if (cookieStorage == null) {
            lock.lock();
            try {
                if (cookieStorage == null) {
                    cookieStorage = new MemoryCookieStorage(cookiesStorageMaxSize);
                }
            } finally {
                lock.unlock();
            }
        }
        return cookieStorage;
    }

    /**
     * 设置全局 Cookie 存储器
     *
     * @param cookieStorage Cookie 存储器对象
     * @return 当前ForestConfiguration实例
     * @since 1.7.4
     */
    public ForestConfiguration setCookieStorage(ForestCookieStorage cookieStorage) {
        this.cookieStorage = cookieStorage;
        return this;
    }

    /**
     * 设置全局 Cookie 存储器类
     *
     * @param cookieStorageClass Cookie 存储器类
     * @return 当前ForestConfiguration实例
     * @since 1.7.4
     */
    public ForestConfiguration setCookieStorage(Class<? extends ForestCookieStorage> cookieStorageClass) {
        this.cookieStorage = getForestObject(cookieStorageClass, true);
        return this;
    }

    /**
     * 获取全局请求池
     *
     * @return Forest请求池
     */
    public ForestRequestPool getPool() {
        if (pool == null) {
            lock.lock();
            try {
                if (pool == null) {
                    pool = new FixedRequestPool(this);
                }
            } finally {
                lock.unlock();
            }
        }
        return pool;
    }

    /**
     * 设置全局请求池
     *
     * @param pool Forest请求池
     */
    public void setPool(ForestRequestPool pool) {
        this.pool = pool;
    }

    /**
     * 获取后端客户端对象缓存
     *
     * @return 后端客户端对象缓存
     * @since 1.5.34
     */
    public ForestCache<String, Object> getBackendClientCache() {
        if (backendClientCache == null) {
            lock.lock();
            try {
                if (backendClientCache == null) {
                    final Duration expireTime = getBackendClientCacheExpireTime();
                    if (expireTime != null) {
                        // 使用 Duration 构造器按总毫秒计算过期时间，修复 getNano() 导致整秒 Duration 过期时间为 0 的问题
                        backendClientCache = new ForestCache<>(getBackendClientCacheMaxSize(), expireTime);
                    } else {
                        backendClientCache = new ForestCache<>(getBackendClientCacheMaxSize(), 6, TimeUnit.HOURS);
                    }
                }
            } finally {
                lock.unlock();
            }
        }
        return backendClientCache;
    }


    /**
     * 从缓存中获取后端客户端对象
     *
     * @param key 缓存的Key
     * @param <T> 后端客户端对象类型
     * @return 后端客户端对象
     */
    public <T> T getBackendClient(String key) {
        final Object client = getBackendClientCache().get(key);
        if (client != null) {
            return (T) client;
        }
        return null;
    }

    /**
     * 缓存后端客户端对象
     *
     * @param key 缓存的Key
     * @param client 后端客户端对象
     */
    public void putBackendClientToCache(String key, Object client) {
        getBackendClientCache().put(key, client);
    }



    /**
     * 注册全局SSL的Key Store信息
     *
     * @param keyStore Key Store信息
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration registerKeyStore(SSLKeyStore keyStore) {
        sslKeyStores.put(keyStore.getId(), keyStore);
        return this;
    }

    /**
     * 根据ID获取全局SSL的Key Store信息
     *
     * @param id Key Store的ID
     * @return {@link SSLKeyStore} 实例
     */
    public SSLKeyStore getKeyStore(String id) {
        return sslKeyStores.get(id);
    }

    /**
     * 根据请求响应数据类型获取数据转换器
     *
     * @param dataType 请求响应数据类型
     * @return 数据转换器
     */
    public ForestConverter getConverter(ForestDataType dataType) {
        ForestConverter converter = getConverterMap().get(dataType);
        if (converter == null) {
            throw new ForestRuntimeException("Can not found converter for type " + dataType.getName());
        }
        if (dataType == ForestDataType.JSON) {
            checkDefaultJsonConverterMultiImplWarning();
        }
        return converter;
    }

    /**
     * 若尚未完成显式转换器绑定与配置定制，则不告警；当全部容器初始化完成且仍实际使用框架自动探测的默认 JSON 转换器时，
     * 检查类路径是否存在多 JSON 库共存并输出一次性 WARN。
     */
    public void checkDefaultJsonConverterMultiImplWarning() {
        final ForestJsonConverter selected = this.autoSelectedJsonConverter;
        if (selected == null
                || this.converterInitializer != null
                || this.configurationCustomizerInitializer != null) {
            return;
        }
        final ForestConverter active = getConverterMapDirect().get(ForestDataType.JSON);
        this.autoSelectedJsonConverter = null;
        if (active == selected && this.jsonConverterSelector != null) {
            this.jsonConverterSelector.warnIfMultipleAvailable(selected);
        }
    }

    /**
     * 获取配置定制延迟回调
     */
    public Runnable getConfigurationCustomizerInitializer() {
        return configurationCustomizerInitializer;
    }

    /**
     * 设置配置定制延迟回调（传入 {@code null} 可解除引用防容器泄漏）
     */
    public ForestConfiguration setConfigurationCustomizerInitializer(Runnable configurationCustomizerInitializer) {
        this.configurationCustomizerInitializer = configurationCustomizerInitializer;
        return this;
    }

    private void ensureConfigurationCustomized() {
        final Runnable initializer = this.configurationCustomizerInitializer;
        if (initializer != null) {
            initializer.run();
        }
    }

    /**
     * 获取延迟转换器初始化回调
     */
    public Runnable getConverterInitializer() {
        return converterInitializer;
    }

    /**
     * 设置延迟转换器初始化回调（如 Spring/Boot 容器按需绑定回调），传 {@code null} 可解除引用防容器泄漏
     */
    public ForestConfiguration setConverterInitializer(Runnable converterInitializer) {
        this.converterInitializer = converterInitializer;
        return this;
    }

    /**
     * 直接获取底层转换器表（不触发懒初始化回调），仅供内部注册阶段使用
     */
    public Map<ForestDataType, ForestConverter> getConverterMapDirect() {
        Map<ForestDataType, ForestConverter> map = this.converterMap;
        if (map == null) {
            map = new NullSafeConverterMap();
            this.converterMap = map;
        }
        return map;
    }

    /**
     * 直接写入单个转换器（不触发懒初始化回调），仅供容器注册/内部初始化使用
     */
    public ForestConfiguration putConverterDirect(ForestDataType dataType, ForestConverter converter) {
        if (dataType == ForestDataType.JSON) {
            this.autoSelectedJsonConverter = null;
        }
        getConverterMapDirect().put(dataType, converter);
        return this;
    }

    /**
     * 获取全局数据转换器表（若挂有容器延迟初始化回调，先确保完成当前可用转换器绑定）
     *
     * @return 数据转换器表
     */
    public Map<ForestDataType, ForestConverter> getConverterMap() {
        final Runnable initializer = this.converterInitializer;
        if (initializer != null) {
            initializer.run();
        }
        return getConverterMapDirect();
    }

    /**
     * 设置全局数据转换器表
     *
     * @param converterMap 数据转换器表
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setConverterMap(Map<ForestDataType, ForestConverter> converterMap) {
        this.autoSelectedJsonConverter = null;
        if (converterMap == null) {
            this.converterMap = new NullSafeConverterMap();
        } else if (converterMap instanceof NullSafeConverterMap) {
            this.converterMap = converterMap;
        } else {
            final NullSafeConverterMap wrapped = new NullSafeConverterMap();
            wrapped.putAll(converterMap);
            this.converterMap = wrapped;
        }
        return this;
    }

    /**
     * 设置合并全局数据转换器表，但不会覆盖整个转换器表
     *
     * @param converterMap 数据转换器表
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration setToMergeConverterMap(Map<ForestDataType, ForestConverter> converterMap) {
        if (converterMap == null) {
            return this;
        }
        if (converterMap.containsKey(ForestDataType.JSON)) {
            this.autoSelectedJsonConverter = null;
        }
        final Map<ForestDataType, ForestConverter> target = getConverterMapDirect();
        for (Map.Entry<ForestDataType, ForestConverter> entry : converterMap.entrySet()) {
            ForestDataType dataType = entry.getKey();
            ForestConverter converter = entry.getValue();
            target.put(dataType, converter);
        }
        return this;
    }


    /**
     * 获取全局变量表
     *
     * @return 全局变量表
     */
    public Map<String, ForestVariable> getVariables() {
        return variables;
    }


    /**
     * 设置全局变量表
     *
     * @param variables 变量表
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration addAllVariables(Map<String, Object> variables) {
        for (Map.Entry<String, Object> entry : variables.entrySet()) {
            setVariableValue(entry.getKey(), entry.getValue());
        }
        return this;
    }

    /**
     * 替换整个全局变量表
     *
     * @param variables 新变量值表
     * @return {@link ForestConfiguration}实例
     */
    public ForestConfiguration setVariables(Map<String, Object> variables) {
        this.variables.clear();
        addAllVariables(variables);
        return this;
    }

    /**
     * 创建请求接口的动态代理实例
     *
     * @param clazz 请求接口类
     * @param <T>   请求接口类泛型
     * @return 动态代理实例
     * @see ForestConfiguration#client(Class)
     */
    public <T> T createInstance(Class<T> clazz) {
        ProxyFactory<T> proxyFactory = getProxyFactory(clazz);
        return proxyFactory.createInstance();
    }

    /**
     * 创建请求接口的动态代理实例
     *
     * @param clazz 请求接口类
     * @param <T>   请求接口类泛型
     * @return 动态代理实例
     */
    public <T> T client(Class<T> clazz) {
        return createInstance(clazz);
    }


    /**
     * 设置全局JSON数据转换器的选择器
     *
     * @param jsonConverterSelector JSON转换器选择策略对象，{@link JSONConverterSelector}类实例
     * @return 当前ForestConfiguration实例
     */
    private ForestConfiguration setJsonConverterSelector(JSONConverterSelector jsonConverterSelector) {
        this.jsonConverterSelector = jsonConverterSelector;
        return this;
    }


    /**
     * 注册全局过滤器
     *
     * @param name        过滤器名称
     * @param filterClass 过滤器类
     * @return 当前ForestConfiguration实例
     */
    public ForestConfiguration registerFilter(String name, Class filterClass) {
        if (!(Filter.class.isAssignableFrom(filterClass))) {
            throw new ForestRuntimeException("Cannot register class \"" + filterClass.getName()
                    + "\" as a filter, filter class must implement Filter interface!");
        }
        filterRegisterMap.put(name, filterClass);
        return this;
    }

    /**
     * 获取全局过滤器注册表中所有过滤器的名称列表
     *
     * @return 过滤器的名称列表
     */
    public List<String> getRegisteredFilterNames() {
        Set<String> nameSet = filterRegisterMap.keySet();
        List<String> names = new ArrayList<>();
        Iterator<String> iterator = nameSet.iterator();
        for (; iterator.hasNext(); ) {
            names.add(iterator.next());
        }
        return names;
    }

    /**
     * 判断全局过滤器注册表是否已存在某个过滤器
     *
     * @param name 过滤器名称
     * @return 如果存在为 {@code true}, 否则为 {@code false}
     */
    public boolean hasFilter(String name) {
        return filterRegisterMap.containsKey(name);
    }

    /**
     * 根据过滤器名称创建新的过滤器实例
     *
     * @param name 过滤器名称
     * @return 新的Filter实例
     */
    public Filter newFilterInstance(String name) {
        Class filterClass = filterRegisterMap.get(name);
        if (filterClass == null) {
            throw new ForestRuntimeException("filter \"" + name + "\" does not exists!");
        }
        try {
            return (Filter) filterClass.newInstance();
        } catch (InstantiationException e) {
            throw new ForestRuntimeException("An error occurred the initialization of filter \"" + name + "\" ! cause: " + e.getMessage(), e);
        } catch (IllegalAccessException e) {
            throw new ForestRuntimeException("An error occurred the initialization of filter \"" + name + "\" ! cause: " + e.getMessage(), e);
        }
    }





    private <R> ForestRequest<R> createRequest(Class<R> clazz) {
        ensureConfigurationCustomized();
        final ForestRequest<R> request = new ForestRequest<>(this);
        request.setBackend(getBackend());
        // 不再提前将全局 timeout/connectTimeout/readTimeout 复制进请求自身字段，确保编程式 request.setTimeout(...) 优先级不被全局专项超时遮蔽
        if (maxRetryCount != null) {
            request.setMaxRetryCount(maxRetryCount);
        }
        if (interceptors != null) {
            for (Class<? extends Interceptor> interceptor : interceptors) {
                request.addInterceptor(interceptor);
            }
        }
        request.setDataType(ForestDataType.AUTO);
        request.setAsyncMode(asyncMode);
        request.setRetryer(getRetryer());
        MethodLifeCycleHandler<?> lifeCycleHandler = new MethodLifeCycleHandler<>(
                 clazz, Object.class);
        request.setLifeCycleHandler(lifeCycleHandler);
        return request;
    }

    private ForestRequest<?> createRequest() {
        return createRequest(Void.class);
    }

    /**
     * 创建通用 {@link ForestRequest} 对象
     *
     * @return {@link ForestRequest} 对象
     */
    public ForestRequest<?> request() {
        return createRequest().setUrl("/");
    }

    /**
     * 创建通用 {@link ForestRequest} 对象
     *
     * @param clazz 返回结果类型
     * @param <R>   返回结果类型泛型参数
     * @return {@link ForestRequest} 对象
     */
    public <R> ForestRequest<R> request(Class<R> clazz) {
        return createRequest(clazz).setUrl("/");
    }

    /**
     * 创建 GET 请求的 {@link ForestRequest} 对象
     *
     * @param url 请求 URL
     * @return {@link ForestRequest} 对象
     */
    public ForestRequest<?> get(String url) {
        return get(url, null);
    }


    /**
     * 创建 GET 请求的 {@link ForestRequest} 对象
     *
     * @param url 请求 URL
     * @param args 字符串模板渲染参数数组
     * @return {@link ForestRequest} 对象
     */
    public ForestRequest<?> get(String url, Object ...args) {
        return createRequest()
                .setType(null)
                .clearTypeChangeHistory()
                .setType(ForestRequestType.GET)
                .setUrl(url, args);
    }

    /**
     * 创建 POST 请求的 {@link ForestRequest} 对象
     *
     * @param url 请求 URL
     * @return {@link ForestRequest} 对象
     */
    public ForestRequest<?> post(String url) {
        return post(url, null);
    }


    /**
     * 创建 POST 请求的 {@link ForestRequest} 对象
     *
     * @param url 请求 URL
     * @param args 字符串模板渲染参数数组
     * @return {@link ForestRequest} 对象
     */
    public ForestRequest<?> post(String url, Object ...args) {
        return createRequest()
                .setType(null)
                .clearTypeChangeHistory()
                .setType(ForestRequestType.POST)
                .setUrl(url, args);
    }

    /**
     * 创建 PUT 请求的 {@link ForestRequest} 对象
     *
     * @param url 请求 URL
     * @return {@link ForestRequest} 对象
     */
    public ForestRequest<?> put(String url) {
        return put(url, null);
    }

    /**
     * 创建 PUT 请求的 {@link ForestRequest} 对象
     *
     * @param url 请求 URL
     * @param args 字符串模板渲染参数数组
     * @return {@link ForestRequest} 对象
     */
    public ForestRequest<?> put(String url, Object ...args) {
        return createRequest()
                .setType(null)
                .clearTypeChangeHistory()
                .setType(ForestRequestType.PUT)
                .setUrl(url, args);
    }

    /**
     * 创建 DELETE 请求的 {@link ForestRequest} 对象
     *
     * @param url 请求 URL
     * @return {@link ForestRequest} 对象
     */
    public ForestRequest<?> delete(String url) {
        return delete(url, null);
    }

    /**
     * 创建 DELETE 请求的 {@link ForestRequest} 对象
     *
     * @param url 请求 URL
     * @param args 字符串模板渲染参数数组
     * @return {@link ForestRequest} 对象
     */
    public ForestRequest<?> delete(String url, Object ...args) {
        return createRequest()
                .setType(null)
                .clearTypeChangeHistory()
                .setType(ForestRequestType.DELETE)
                .setUrl(url, args);
    }

    /**
     * 创建 HEAD 请求的 {@link ForestRequest} 对象
     *
     * @param url 请求 URL
     * @return {@link ForestRequest} 对象
     */
    public ForestRequest<?> head(String url) {
        return head(url, null);
    }

    /**
     * 创建 HEAD 请求的 {@link ForestRequest} 对象
     *
     * @param url 请求 URL
     * @param args 字符串模板渲染参数数组
     * @return {@link ForestRequest} 对象
     */
    public ForestRequest<?> head(String url, Object ...args) {
        return createRequest()
                .setType(null)
                .clearTypeChangeHistory()
                .setType(ForestRequestType.HEAD)
                .setUrl(url, args);
    }

    /**
     * 创建 PATCH 请求的 {@link ForestRequest} 对象
     *
     * @param url 请求 URL
     * @return {@link ForestRequest} 对象
     */
    public ForestRequest<?> patch(String url) {
        return patch(url, null);
    }

    /**
     * 创建 PATCH 请求的 {@link ForestRequest} 对象
     *
     * @param url 请求 URL
     * @param args 字符串模板渲染参数数组
     * @return {@link ForestRequest} 对象
     */
    public ForestRequest<?> patch(String url, Object ...args) {
        return createRequest()
                .setType(null)
                .clearTypeChangeHistory()
                .setType(ForestRequestType.PATCH)
                .setUrl(url, args);
    }

    /**
     * 创建 OPTIONS 请求的 {@link ForestRequest} 对象
     *
     * @param url 请求 URL
     * @return {@link ForestRequest} 对象
     */
    public ForestRequest<?> options(String url) {
        return options(url, null);
    }

    /**
     * 创建 OPTIONS 请求的 {@link ForestRequest} 对象
     *
     * @param url 请求 URL
     * @param args 字符串模板渲染参数数组
     * @return {@link ForestRequest} 对象
     */
    public ForestRequest<?> options(String url, Object ...args) {
        return createRequest()
                .setType(null)
                .clearTypeChangeHistory()
                .setType(ForestRequestType.OPTIONS)
                .setUrl(url, args);
    }

    /**
     * 创建 TRACE 请求的 {@link ForestRequest} 对象
     *
     * @param url 请求 URL
     * @return {@link ForestRequest} 对象
     */
    public ForestRequest<?> trace(String url) {
        return trace(url, null);
    }

    /**
     * 创建 TRACE 请求的 {@link ForestRequest} 对象
     *
     * @param url 请求 URL
     * @param args 字符串模板渲染参数数组
     * @return {@link ForestRequest} 对象
     */
    public ForestRequest<?> trace(String url, Object ...args) {
        return createRequest()
                .setType(null)
                .clearTypeChangeHistory()
                .setType(ForestRequestType.TRACE)
                .setUrl(url, args);
    }


}
