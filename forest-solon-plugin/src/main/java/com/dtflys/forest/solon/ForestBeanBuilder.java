package com.dtflys.forest.solon;

import com.dtflys.forest.Forest;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.config.SolonForestProperties;
import com.dtflys.forest.converter.ForestConverter;
import com.dtflys.forest.converter.auto.DefaultAutoConverter;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.interceptor.SolonInterceptorFactory;
import com.dtflys.forest.logging.DefaultLogHandler;
import com.dtflys.forest.logging.ForestLogHandler;
import com.dtflys.forest.logging.ForestLogger;
import com.dtflys.forest.reflection.SolonObjectFactory;
import com.dtflys.forest.solon.properties.ForestConfigurationProperties;
import com.dtflys.forest.solon.properties.ForestConvertProperties;
import com.dtflys.forest.solon.properties.ForestConverterItemProperties;
import com.dtflys.forest.solon.properties.ForestSSLKeyStoreProperties;
import com.dtflys.forest.ssl.SSLKeyStore;
import com.dtflys.forest.ssl.SSLSocketFactoryBuilder;
import com.dtflys.forest.utils.ForestDataType;
import com.dtflys.forest.utils.StringUtils;
import org.noear.solon.Utils;
import org.noear.solon.core.util.ClassUtil;
import org.noear.solon.core.wrap.ClassWrap;
import org.noear.solon.core.wrap.FieldWrap;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.TrustManager;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.*;

/**
 * @author noear
 * @since 1.11
 * */
public class ForestBeanBuilder {
    private static final ForestLogger log = ForestLogger.getLogger(ForestBeanBuilder.class);

    private SolonForestProperties properties;
    private SolonObjectFactory forestObjectFactory;

    private SolonInterceptorFactory forestInterceptorFactory;

    private ForestConfigurationProperties forestConfigurationProperties;

    public ForestBeanBuilder(
            ForestConfigurationProperties forestConfigurationProperties,
            SolonForestProperties properties,
            SolonObjectFactory forestObjectFactory,
            SolonInterceptorFactory forestInterceptorFactory) {
        this.forestConfigurationProperties = forestConfigurationProperties;
        this.properties = properties;
        this.forestObjectFactory = forestObjectFactory;
        this.forestInterceptorFactory = forestInterceptorFactory;
    }


    public ForestConfiguration build() {
        String id = forestConfigurationProperties.getBeanId();
        if (StringUtils.isBlank(id)) {
            id = "forestConfiguration";
            forestConfigurationProperties.setBeanId(id);
        }
        
        ForestConfiguration forestConfiguration = Forest.config(id);

        // 先挂载属性与容器工厂，再延迟/按需解析 LogHandler，避免提前退化为 DefaultObjectFactory
        forestConfiguration.setProperties(properties);
        forestConfiguration.setForestObjectFactory(forestObjectFactory);
        forestConfiguration.setInterceptorFactory(forestInterceptorFactory);

        final Class<? extends ForestLogHandler> logHandlerClass = forestConfigurationProperties.getLogHandler();
        if (forestObjectFactory != null) {
            forestObjectFactory.setContainerReady(false);
        }
        forestConfiguration.setLogHandlerInitializer(() -> bindSolonLogHandler(forestConfiguration, logHandlerClass, false));

        forestConfiguration.setMaxAsyncThreadSize(forestConfigurationProperties.getMaxAsyncThreadSize());
        forestConfiguration.setMaxAsyncQueueSize(forestConfigurationProperties.getMaxAsyncQueueSize());
        forestConfiguration.setAsyncRejectPolicyClass(forestConfigurationProperties.getAsyncRejectPolicyClass());
        forestConfiguration.setMaxConnections(forestConfigurationProperties.getMaxConnections());
        forestConfiguration.setMaxRouteConnections(forestConfigurationProperties.getMaxRouteConnections());
        forestConfiguration.setAsyncMode(forestConfigurationProperties.getAsyncMode());
        forestConfiguration.setConnectTimeout(forestConfigurationProperties.getConnectTimeoutMillis());
        forestConfiguration.setTimeout(forestConfigurationProperties.getTimeout());
        forestConfiguration.setReadTimeout(forestConfigurationProperties.getReadTimeoutMillis());
        forestConfiguration.setCharset(forestConfigurationProperties.getCharset());
        forestConfiguration.setRetryer(forestConfigurationProperties.getRetryer());
        forestConfiguration.setMaxRetryCount(forestConfigurationProperties.getMaxRetryCount());
        forestConfiguration.setMaxRetryInterval(forestConfigurationProperties.getMaxRetryInterval());
        forestConfiguration.setAutoRedirection(forestConfigurationProperties.isAutoRedirection());
        forestConfiguration.setLogEnabled(forestConfigurationProperties.isLogEnabled());
        forestConfiguration.setLogRequest(forestConfigurationProperties.isLogRequest());
        forestConfiguration.setLogRequestHeaders(forestConfigurationProperties.isLogRequestHeaders());
        forestConfiguration.setLogRequestBody(forestConfigurationProperties.isLogRequestBody());
        forestConfiguration.setLogResponseStatus(forestConfigurationProperties.isLogResponseStatus());
        forestConfiguration.setLogResponseHeaders(forestConfigurationProperties.isLogResponseHeaders());
        forestConfiguration.setLogResponseContent(forestConfigurationProperties.isLogResponseContent());
        forestConfiguration.setBackendName(forestConfigurationProperties.getBackend());
        forestConfiguration.setBaseAddressScheme(forestConfigurationProperties.getBaseAddressScheme());
        forestConfiguration.setBaseAddressHost(forestConfigurationProperties.getBaseAddressHost());
        forestConfiguration.setBaseAddressPort(forestConfigurationProperties.getBaseAddressPort());
        forestConfiguration.setBaseAddressSourceClass(forestConfigurationProperties.getBaseAddressSource());
        forestConfiguration.setSuccessWhenClass(forestConfigurationProperties.getSuccessWhen());
        forestConfiguration.setRetryWhenClass(forestConfigurationProperties.getRetryWhen());
        forestConfiguration.setInterceptors(forestConfigurationProperties.getInterceptors());
        forestConfiguration.setSslProtocol(forestConfigurationProperties.getSslProtocol());
        forestConfiguration.setVariables(forestConfigurationProperties.getVariables());


        List<ForestSSLKeyStoreProperties> sslKeyStorePropertiesList = forestConfigurationProperties.getSslKeyStores();
        Map<String, SSLKeyStore> sslKeystoreMap = new LinkedHashMap<>();
        for (ForestSSLKeyStoreProperties keyStoreProperties : sslKeyStorePropertiesList) {
            registerSSLKeyStoreBean(sslKeystoreMap, keyStoreProperties);
        }

        forestConfiguration.setSslKeyStores(sslKeystoreMap);

        Map<String, Class> filters = forestConfigurationProperties.getFilters();
        for (Map.Entry<String, Class> entry : filters.entrySet()) {
            String filterName = entry.getKey();
            Class filterClass = entry.getValue();
            forestConfiguration.registerFilter(filterName, filterClass);
        }

        ForestConvertProperties convertProperties = forestConfigurationProperties.getConverters();
        if (convertProperties != null) {
            registerConverter(forestConfiguration, ForestDataType.TEXT, convertProperties.getText());
            registerConverter(forestConfiguration, ForestDataType.JSON, convertProperties.getJson());
            registerConverter(forestConfiguration, ForestDataType.XML, convertProperties.getXml());
            registerConverter(forestConfiguration, ForestDataType.BINARY, convertProperties.getBinary());
            registerConverter(forestConfiguration, ForestDataType.PROTOBUF, convertProperties.getProtobuf());
        }

        return forestConfiguration;
    }

    /**
     * 在 Solon 容器加载完成（或首次访问且已被注册 Bean 就绪）时解析并原子发布 {@link ForestLogHandler}
     */
    public void bindSolonLogHandler(
            final ForestConfiguration forestConfiguration,
            final Class<? extends ForestLogHandler> configuredLogHandlerClass,
            final boolean containerReadyNow) {
        if (forestConfiguration == null || forestConfiguration.getLogHandlerInitializer() == null) {
            return;
        }
        if (containerReadyNow && forestObjectFactory != null) {
            forestObjectFactory.setContainerReady(true);
        }
        ForestLogHandler resolved = null;
        final boolean hasExplicitCustomClass = configuredLogHandlerClass != null
                && configuredLogHandlerClass != DefaultLogHandler.class;
        if (hasExplicitCustomClass) {
            resolved = forestObjectFactory != null ? forestObjectFactory.getBeanIfPresent(configuredLogHandlerClass) : null;
            if (resolved == null) {
                if (!containerReadyNow) {
                    return;
                }
                resolved = forestConfiguration.getForestObject(configuredLogHandlerClass);
            }
        } else if (forestObjectFactory != null && forestObjectFactory.isReady() || containerReadyNow) {
            if (forestObjectFactory != null) {
                // 过滤 DefaultLogHandler，仅识别自定义实现的容器中 Bean
                final List<ForestLogHandler> customBeans = new ArrayList<>();
                final org.noear.solon.core.AppContext ctx = forestObjectFactory.getAppContext();
                if (ctx != null) {
                    for (ForestLogHandler candidate : ctx.getBeansOfType(ForestLogHandler.class)) {
                        if (candidate != null && candidate.getClass() != DefaultLogHandler.class) {
                            customBeans.add(candidate);
                        }
                    }
                }
                if (customBeans.size() == 1) {
                    resolved = customBeans.get(0);
                } else if (customBeans.size() > 1) {
                    log.warn("[Forest] Multiple custom ForestLogHandler beans found in Solon context; keeping DefaultLogHandler.");
                }
            }
        } else {
            return;
        }
        forestConfiguration.applyResolvedLogHandler(resolved);
    }

    public Class<? extends ForestLogHandler> getConfiguredLogHandlerClass() {
        return forestConfigurationProperties.getLogHandler();
    }


    private void registerConverter(ForestConfiguration configuration, ForestDataType dataType, ForestConverterItemProperties converterItemProperties) {
        if (converterItemProperties == null) {
            return;
        }

        Class type = converterItemProperties.getType();

        if (type != null) {
            ForestConverter converter = null;
            try {
                Constructor<?>[] constructors = type.getConstructors();
                // 按参数个数降序排列：优先尝试多参容器注入构造，缺失依赖时跳过回退 0 参构造，构造成功后立即 break 防止被覆盖
                Arrays.sort(constructors, (c1, c2) -> Integer.compare(c2.getParameterCount(), c1.getParameterCount()));
                for (Constructor<?> constructor : constructors) {
                    Parameter[] params = constructor.getParameters();
                    if (params.length == 0) {
                        converter = (ForestConverter) constructor.newInstance(new Object[0]);
                        break;
                    } else {
                        Object[] args = new Object[params.length];
                        Class<?>[] pTypes = constructor.getParameterTypes();
                        boolean allResolved = true;
                        for (int i = 0; i < params.length; i++) {
                            Class<?> pType = pTypes[i];
                            if (ForestConfiguration.class.isAssignableFrom(pType)) {
                                args[i] = configuration;
                            } else if (DefaultAutoConverter.class.isAssignableFrom(pType)) {
                                args[i] = configuration.getConverterMapDirect().get(ForestDataType.AUTO);
                                if (args[i] == null) {
                                    allResolved = false;
                                    break;
                                }
                            } else {
                                Object bean = forestObjectFactory != null ? forestObjectFactory.getBeanIfPresent(pType) : null;
                                if (bean == null) {
                                    allResolved = false;
                                    break;
                                }
                                args[i] = bean;
                            }
                        }
                        if (allResolved) {
                            converter = (ForestConverter) constructor.newInstance(args);
                            break;
                        }
                    }
                }
                if (converter == null) {
                    throw new ForestRuntimeException("[Forest] Convert type '" + type.getName() + "' cannot be initialized: no suitable constructor found!");
                }

                Map<String, Object> parameters = converterItemProperties.getParameters();

                ClassWrap classWrap = ClassWrap.get(type);

                //for (FieldWrap fw : classWrap.getAllFieldWraps()) {
                for (FieldWrap fw : getAllFieldWraps(classWrap)) {
                    String name = fw.getName();
                    Object value = parameters.get(name);

                    if (value != null) {
                        try {
                            fw.setValue(converter, value, false);
                        } catch (Throwable e) {
                            e = Utils.throwableUnwrap(e);

                            if (e instanceof IllegalAccessException) {
                                throw new ForestRuntimeException("An error occurred during setting the property " + type.getName() + "." + name, e);
                            }

                            if (e instanceof InvocationTargetException) {
                                throw new ForestRuntimeException("An error occurred during setting the property " + type.getName() + "." + name, e);
                            }

                            throw new RuntimeException(e);
                        }

                    }
                }
                configuration.getConverterMap().put(dataType, converter);
            } catch (InstantiationException e) {
                throw new ForestRuntimeException("[Forest] Convert type '" + type.getName() + "' cannot be initialized!", e);
            } catch (IllegalAccessException e) {
                throw new ForestRuntimeException("[Forest] Convert type '" + type.getName() + "' cannot be initialized!", e);
            } catch (InvocationTargetException e) {
                throw new ForestRuntimeException("[Forest] Convert type '" + type.getName() + "' cannot be initialized!", e);
            }
        }
    }

    public Collection<FieldWrap> getAllFieldWraps(ClassWrap classWrap) throws IllegalAccessException, IllegalArgumentException,
            InvocationTargetException {

        //兼容 3.0 前后
        for (Method m1 : ClassWrap.class.getMethods()) {
            if ("getAllFieldWraps".equals(m1.getName())) {
                return (Collection<FieldWrap>) m1.invoke(classWrap);
            } else if ("getFieldWraps".equals(m1.getName())) {
                return ((Map<String, FieldWrap>) m1.invoke(classWrap)).values();
            }
        }

        return Collections.emptyList();
    }

    public void registerSSLKeyStoreBean(Map<String, SSLKeyStore> map, ForestSSLKeyStoreProperties sslKeyStoreProperties) {
        String id = sslKeyStoreProperties.getId();
        if (StringUtils.isBlank(id)) {
            throw new ForestRuntimeException("[Forest] Property 'id' of SSL keystore can not be empty or blank");
        }
        if (map.containsKey(id)) {
            throw new ForestRuntimeException("[Forest] Duplicate SSL keystore id '" + id + "'");
        }


        SSLKeyStore sslKeyStore = createSSLKeyStoreBean(id,
                sslKeyStoreProperties.getType(),
                sslKeyStoreProperties.getFile(),
                sslKeyStoreProperties.getKeystorePass(),
                sslKeyStoreProperties.getCertPass(),
                sslKeyStoreProperties.getProtocols(),
                sslKeyStoreProperties.getCipherSuites(),
                sslKeyStoreProperties.getTrustManager(),
                sslKeyStoreProperties.getHostnameVerifier(),
                sslKeyStoreProperties.getSslSocketFactoryBuilder());
        map.put(id, sslKeyStore);
    }

    public static SSLKeyStore createSSLKeyStoreBean(String id,
                                                    String keystoreType,
                                                    String filePath,
                                                    String keystorePass,
                                                    String certPass,
                                                    String protocolsStr,
                                                    String cipherSuitesStr,
                                                    String trustManagerClass,
                                                    String hostnameVerifierClass,
                                                    String sslSocketFactoryBuilderClass) {


        TrustManager trustManager = ClassUtil.tryInstance(trustManagerClass);
        HostnameVerifier hostnameVerifier = ClassUtil.tryInstance(hostnameVerifierClass);
        SSLSocketFactoryBuilder sslSocketFactoryBuilder = ClassUtil.tryInstance(sslSocketFactoryBuilderClass);

        SSLKeyStore sslKeyStore = new SSLKeyStore(id, keystoreType, filePath, keystorePass, certPass, trustManager, hostnameVerifier, sslSocketFactoryBuilder);

        if (StringUtils.isNotEmpty(protocolsStr)) {
            String[] strs = protocolsStr.split("[ /t]*,[ /t]*");
            String[] protocols = new String[strs.length];
            for (int i = 0; i < strs.length; i++) {
                protocols[i] = strs[i].trim();
            }
            sslKeyStore.setProtocols(protocols);
        }
        if (StringUtils.isNotEmpty(cipherSuitesStr)) {
            String[] strs = cipherSuitesStr.split("[ /t]*,[ /t]*");
            String[] cipherSuites = new String[strs.length];
            for (int i = 0; i < strs.length; i++) {
                cipherSuites[i] = strs[i].trim();
            }
            sslKeyStore.setCipherSuites(cipherSuites);
        }
        return sslKeyStore;
    }
}
