package com.dtflys.forest.springboot;

import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.config.SpringForestProperties;
import com.dtflys.forest.converter.ForestConverter;
import com.dtflys.forest.converter.auto.DefaultAutoConverter;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.interceptor.SpringInterceptorFactory;
import com.dtflys.forest.logging.ForestLogHandler;
import com.dtflys.forest.reflection.SpringForestObjectFactory;
import com.dtflys.forest.scanner.ClassPathClientScanner;
import com.dtflys.forest.schema.ForestConfigurationBeanDefinitionParser;
import com.dtflys.forest.spring.ConverterBeanListener;
import com.dtflys.forest.spring.ForestConfigurationCustomizerBeanListener;
import com.dtflys.forest.spring.ForestLogHandlerBeanListener;
import com.dtflys.forest.springboot.annotation.ForestScannerRegister;
import com.dtflys.forest.springboot.properties.ForestConfigurationProperties;
import com.dtflys.forest.springboot.properties.ForestConvertProperties;
import com.dtflys.forest.springboot.properties.ForestConverterItemProperties;
import com.dtflys.forest.springboot.properties.ForestSSLKeyStoreProperties;
import com.dtflys.forest.utils.ForestDataType;
import com.dtflys.forest.utils.StringUtils;
import org.springframework.beans.factory.BeanCurrentlyInCreationException;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.beans.factory.support.ManagedMap;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.cglib.core.ReflectUtils;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.ResourceLoaderAware;
import org.springframework.core.io.ResourceLoader;

import java.beans.PropertyDescriptor;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public class ForestBeanRegister implements ResourceLoaderAware, BeanDefinitionRegistryPostProcessor {

    private final ConfigurableApplicationContext applicationContext;

    private ResourceLoader resourceLoader;

    private SpringForestProperties properties;
    private SpringForestObjectFactory forestObjectFactory;

    private SpringInterceptorFactory forestInterceptorFactory;

    private ForestConfigurationProperties forestConfigurationProperties;


    public ForestBeanRegister(
            ConfigurableApplicationContext applicationContext,
            ForestConfigurationProperties forestConfigurationProperties,
            SpringForestProperties properties,
            SpringForestObjectFactory forestObjectFactory,
            SpringInterceptorFactory forestInterceptorFactory) {
        this.applicationContext = applicationContext;
        this.properties = properties;
        this.forestObjectFactory = forestObjectFactory;
        this.forestConfigurationProperties = forestConfigurationProperties;
        this.forestInterceptorFactory = forestInterceptorFactory;
    }

    @Override
    public void setResourceLoader(ResourceLoader resourceLoader) {
        this.resourceLoader = resourceLoader;
    }

    @Override
    public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
        // BeanDefinitionRegistryPostProcessor 执行早于 ConfigurationPropertiesBindingPostProcessor，
        // 需先通过 Spring Boot Binder 显式绑定 forest.* 配置，确保 application.yml 属性（如 bean-id）完整生效
        Binder.get(applicationContext.getEnvironment())
                .bind("forest", Bindable.ofInstance(forestConfigurationProperties));
        registerForestConfiguration();
        registerScanner();
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
    }


    public ForestConfiguration registerForestConfiguration() {
        BeanDefinitionBuilder beanDefinitionBuilder = BeanDefinitionBuilder.genericBeanDefinition(ForestConfiguration.class);
        String id = forestConfigurationProperties.getBeanId();
        if (StringUtils.isBlank(id)) {
            id = "forestConfiguration";
        }

        Class<? extends ForestLogHandler> logHandlerClass = forestConfigurationProperties.getLogHandler();

        beanDefinitionBuilder
                .addPropertyValue("maxAsyncThreadSize", forestConfigurationProperties.getMaxAsyncThreadSize())
                .addPropertyValue("maxAsyncQueueSize", forestConfigurationProperties.getMaxAsyncQueueSize())
                .addPropertyValue("asyncRejectPolicyClass", forestConfigurationProperties.getAsyncRejectPolicyClass())
                .addPropertyValue("maxConnections", forestConfigurationProperties.getMaxConnections())
                .addPropertyValue("maxRouteConnections", forestConfigurationProperties.getMaxRouteConnections())
                .addPropertyValue("asyncMode", forestConfigurationProperties.getAsyncMode())
                .addPropertyValue("timeout", forestConfigurationProperties.getTimeout())
                .addPropertyValue("connectTimeout", forestConfigurationProperties.getConnectTimeoutMillis())
                .addPropertyValue("readTimeout", forestConfigurationProperties.getReadTimeoutMillis())
                .addPropertyValue("charset", forestConfigurationProperties.getCharset())
                .addPropertyValue("retryer", forestConfigurationProperties.getRetryer())
                .addPropertyValue("maxRetryCount", forestConfigurationProperties.getMaxRetryCount())
                .addPropertyValue("maxRetryInterval", forestConfigurationProperties.getMaxRetryInterval())
                .addPropertyValue("autoRedirection", forestConfigurationProperties.isAutoRedirection())
                .addPropertyValue("logEnabled", forestConfigurationProperties.isLogEnabled())
                .addPropertyValue("logRequest", forestConfigurationProperties.isLogRequest())
                .addPropertyValue("logRequestHeaders", forestConfigurationProperties.isLogRequestHeaders())
                .addPropertyValue("logRequestBody", forestConfigurationProperties.isLogRequestBody())
                .addPropertyValue("logResponseStatus", forestConfigurationProperties.isLogResponseStatus())
                .addPropertyValue("logResponseHeaders", forestConfigurationProperties.isLogResponseHeaders())
                .addPropertyValue("logResponseContent", forestConfigurationProperties.isLogResponseContent())
                .addPropertyValue("backendName", forestConfigurationProperties.getBackend())
                .addPropertyValue("backendClientCacheMaxSize", forestConfigurationProperties.getBackendClientCacheMaxSize())
                .addPropertyValue("backendClientCacheExpireTime", forestConfigurationProperties.getBackendClientCacheExpireTime())
                .addPropertyValue("baseAddressScheme", forestConfigurationProperties.getBaseAddressScheme())
                .addPropertyValue("baseAddressHost", forestConfigurationProperties.getBaseAddressHost())
                .addPropertyValue("baseAddressPort", forestConfigurationProperties.getBaseAddressPort())
                .addPropertyValue("baseAddressSourceClass", forestConfigurationProperties.getBaseAddressSource())
                .addPropertyValue("successWhenClass", forestConfigurationProperties.getSuccessWhen())
                .addPropertyValue("retryWhenClass", forestConfigurationProperties.getRetryWhen())
                .addPropertyValue("interceptors", forestConfigurationProperties.getInterceptors())
                .addPropertyValue("sslProtocol", forestConfigurationProperties.getSslProtocol())
                .addPropertyValue("variables", forestConfigurationProperties.getVariables())
                .setLazyInit(false)
                .setFactoryMethod("createNewConfiguration")
                .setRole(BeanDefinition.ROLE_INFRASTRUCTURE)
                .addConstructorArgValue(id);


        List<ForestSSLKeyStoreProperties> sslKeyStorePropertiesList = forestConfigurationProperties.getSslKeyStores();
        ManagedMap<String, BeanDefinition> sslKeystoreMap = new ManagedMap<>();
        for (ForestSSLKeyStoreProperties keyStoreProperties : sslKeyStorePropertiesList) {
            registerSSLKeyStoreBean(sslKeystoreMap, keyStoreProperties);
        }

        BeanDefinition beanDefinition = beanDefinitionBuilder.getRawBeanDefinition();
        beanDefinition.getPropertyValues().addPropertyValue("sslKeyStores", sslKeystoreMap);

        BeanDefinitionRegistry beanFactory = (BeanDefinitionRegistry) applicationContext.getBeanFactory();
        beanFactory.registerBeanDefinition(id, beanDefinition);

        ForestConfiguration configuration = applicationContext.getBean(id, ForestConfiguration.class);
        if (forestObjectFactory != null) {
            // 在延迟监听器完成容器就绪回调前标记未就绪，避免 @LogHandler 在容器尚未刷新完成时缓存裸实例
            forestObjectFactory.setContainerReady(false);
        }
        configuration.setProperties(properties);
        configuration.setForestObjectFactory(forestObjectFactory);
        configuration.setInterceptorFactory(forestInterceptorFactory);

        final ForestLogHandlerBeanListener logHandlerListener = registerLogHandlerBeanListener(id, configuration, logHandlerClass);
        configuration.setLogHandlerInitializer(logHandlerListener::ensureLogHandlerBound);

        Map<String, Class> filters = forestConfigurationProperties.getFilters();
        for (Map.Entry<String, Class> entry : filters.entrySet()) {
            String filterName = entry.getKey();
            Class filterClass = entry.getValue();
            configuration.registerFilter(filterName, filterClass);
        }

        // 将 YAML 声明式转换器解析延后至 ConverterBeanListener（SmartInitializingSingleton + 首次访问懒回调），
        // 避免在 postProcessBeanDefinitionRegistry 阶段 Spring ObjectMapper/BeanPostProcessor 尚未就绪时过早实例化或缓存裸 ObjectMapper
        final ConverterBeanListener listener = registerConverterBeanListener(configuration);
        final ForestConvertProperties convertProperties = forestConfigurationProperties.getConverters();
        if (convertProperties != null) {
            listener.setConfiguredConverterResolver((ctx, cfg) -> resolveConfiguredConverters(ctx, cfg, convertProperties));
        }
        configuration.setConverterInitializer(listener::ensureConvertersBound);

        final ForestConfigurationCustomizerBeanListener customizerListener =
                registerConfigurationCustomizerBeanListener(id, configuration, listener, logHandlerListener);
        configuration.setConfigurationCustomizerInitializer(customizerListener::ensureCustomizersApplied);
        return configuration;
    }

    public ForestConfigurationCustomizerBeanListener registerConfigurationCustomizerBeanListener(
            String configId,
            ForestConfiguration forestConfiguration,
            ConverterBeanListener converterBeanListener,
            ForestLogHandlerBeanListener logHandlerBeanListener) {
        BeanDefinitionBuilder beanDefinitionBuilder = BeanDefinitionBuilder.genericBeanDefinition(ForestConfigurationCustomizerBeanListener.class);
        beanDefinitionBuilder.setRole(BeanDefinition.ROLE_INFRASTRUCTURE);
        BeanDefinition beanDefinition = beanDefinitionBuilder.getRawBeanDefinition();
        beanDefinition.getPropertyValues().addPropertyValue("forestConfiguration", forestConfiguration);
        beanDefinition.getPropertyValues().addPropertyValue("converterBeanListener", converterBeanListener);
        beanDefinition.getPropertyValues().addPropertyValue("logHandlerBeanListener", logHandlerBeanListener);
        BeanDefinitionRegistry beanFactory = (BeanDefinitionRegistry) applicationContext.getBeanFactory();
        String beanName = configId + ".forestConfigurationCustomizerBeanListener";
        beanFactory.registerBeanDefinition(beanName, beanDefinition);
        return applicationContext.getBean(beanName, ForestConfigurationCustomizerBeanListener.class);
    }

    public ForestLogHandlerBeanListener registerLogHandlerBeanListener(
            String configId,
            ForestConfiguration forestConfiguration,
            Class<? extends ForestLogHandler> configuredLogHandlerClass) {
        BeanDefinitionBuilder beanDefinitionBuilder = BeanDefinitionBuilder.genericBeanDefinition(ForestLogHandlerBeanListener.class);
        beanDefinitionBuilder.setRole(BeanDefinition.ROLE_INFRASTRUCTURE);
        BeanDefinition beanDefinition = beanDefinitionBuilder.getRawBeanDefinition();
        beanDefinition.getPropertyValues().addPropertyValue("forestConfiguration", forestConfiguration);
        beanDefinition.getPropertyValues().addPropertyValue("forestObjectFactory", forestObjectFactory);
        beanDefinition.getPropertyValues().addPropertyValue("configuredLogHandlerClass", configuredLogHandlerClass);
        BeanDefinitionRegistry beanFactory = (BeanDefinitionRegistry) applicationContext.getBeanFactory();
        String beanName = configId + ".forestLogHandlerBeanListener";
        beanFactory.registerBeanDefinition(beanName, beanDefinition);
        return applicationContext.getBean(beanName, ForestLogHandlerBeanListener.class);
    }

    public ConverterBeanListener registerConverterBeanListener(ForestConfiguration forestConfiguration) {
        BeanDefinitionBuilder beanDefinitionBuilder = BeanDefinitionBuilder.genericBeanDefinition(ConverterBeanListener.class);
        beanDefinitionBuilder.setRole(BeanDefinition.ROLE_INFRASTRUCTURE);
        BeanDefinition beanDefinition = beanDefinitionBuilder.getRawBeanDefinition();
        beanDefinition.getPropertyValues().addPropertyValue("forestConfiguration", forestConfiguration);
        BeanDefinitionRegistry beanFactory = (BeanDefinitionRegistry) applicationContext.getBeanFactory();
        beanFactory.registerBeanDefinition("forestConverterBeanListener", beanDefinition);
        return applicationContext.getBean("forestConverterBeanListener", ConverterBeanListener.class);
    }

    private ConverterBeanListener.ConfiguredResolveResult resolveConfiguredConverters(
            ApplicationContext context,
            ForestConfiguration configuration,
            ForestConvertProperties convertProperties) {
        final Map<ForestDataType, ForestConverter> resolved = new LinkedHashMap<>();
        final boolean[] incomplete = new boolean[]{false};
        resolveConverterItem(context, configuration, ForestDataType.TEXT, convertProperties.getText(), resolved, incomplete);
        resolveConverterItem(context, configuration, ForestDataType.JSON, convertProperties.getJson(), resolved, incomplete);
        resolveConverterItem(context, configuration, ForestDataType.XML, convertProperties.getXml(), resolved, incomplete);
        resolveConverterItem(context, configuration, ForestDataType.BINARY, convertProperties.getBinary(), resolved, incomplete);
        resolveConverterItem(context, configuration, ForestDataType.PROTOBUF, convertProperties.getProtobuf(), resolved, incomplete);
        return new ConverterBeanListener.ConfiguredResolveResult(resolved, incomplete[0]);
    }

    private void resolveConverterItem(
            ApplicationContext context,
            ForestConfiguration configuration,
            ForestDataType dataType,
            ForestConverterItemProperties converterItemProperties,
            Map<ForestDataType, ForestConverter> resolved,
            boolean[] incomplete) {
        if (converterItemProperties == null) {
            return;
        }
        Class<?> type = converterItemProperties.getType();
        if (type == null) {
            return;
        }
        final ForestConverter converter = instantiateConverter(context, configuration, type, converterItemProperties.getParameters(), incomplete);
        if (converter != null) {
            resolved.put(dataType, converter);
        }
    }

    private ForestConverter instantiateConverter(
            ApplicationContext context,
            ForestConfiguration configuration,
            Class<?> type,
            Map<String, Object> parameters,
            boolean[] incomplete) {
        ForestConverter converter = null;
        final ConfigurableListableBeanFactory beanFactory = context instanceof ConfigurableApplicationContext
                ? ((ConfigurableApplicationContext) context).getBeanFactory()
                : null;
        try {
            Constructor<?>[] constructors = type.getConstructors();
            // 使用严格对称的降序比较器：优先尝试参数最多的构造器，成功后立即 break
            List<Constructor<?>> sortedConstructs = Arrays.stream(constructors)
                    .sorted((cons1, cons2) -> Integer.compare(cons2.getParameterCount(), cons1.getParameterCount()))
                    .collect(Collectors.toList());

            boolean blockedByCreatingDep = false;
            for (Constructor<?> constructor : sortedConstructs) {
                Parameter[] params = constructor.getParameters();
                if (params.length == 0) {
                    converter = (ForestConverter) constructor.newInstance(new Object[0]);
                    break;
                }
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
                        // 仅从 Spring 容器已注册的 Bean 解析依赖；若容器不存在该 Bean 则跳过此多参构造器，
                        // 自然回退至转换器 0 参构造（避免无 ObjectMapper Bean 时误造裸 ObjectMapper 破坏 Forest 默认特性）
                        if (beanFactory != null) {
                            final String[] candidateNames = beanFactory.getBeanNamesForType(pType, true, false);
                            if (candidateNames.length == 0) {
                                allResolved = false;
                                break;
                            }
                            boolean depCreating = false;
                            for (String candidateName : candidateNames) {
                                if (beanFactory.isCurrentlyInCreation(candidateName)) {
                                    depCreating = true;
                                    break;
                                }
                            }
                            if (depCreating) {
                                blockedByCreatingDep = true;
                                allResolved = false;
                                break;
                            }
                        }
                        try {
                            Object bean = context.getBeanProvider(pType).getIfAvailable();
                            if (bean == null) {
                                allResolved = false;
                                break;
                            }
                            args[i] = bean;
                        } catch (BeanCurrentlyInCreationException e) {
                            blockedByCreatingDep = true;
                            allResolved = false;
                            break;
                        }
                    }
                }
                if (allResolved) {
                    converter = (ForestConverter) constructor.newInstance(args);
                    break;
                }
                if (blockedByCreatingDep) {
                    // 依赖 Bean 正在创建中，先挂起等待后续完成阶段重试，不用 0 参构造覆盖
                    incomplete[0] = true;
                    return null;
                }
            }

            // 仅当类不存在 0 参构造且容器内未命中依赖时，作为最后兜底尝试对依赖反射无参构造
            if (converter == null) {
                for (Constructor<?> constructor : sortedConstructs) {
                    Class<?>[] pTypes = constructor.getParameterTypes();
                    if (pTypes.length == 0) {
                        continue;
                    }
                    Object[] args = new Object[pTypes.length];
                    boolean allResolved = true;
                    for (int i = 0; i < pTypes.length; i++) {
                        Class<?> pType = pTypes[i];
                        if (ForestConfiguration.class.isAssignableFrom(pType)) {
                            args[i] = configuration;
                        } else if (DefaultAutoConverter.class.isAssignableFrom(pType)) {
                            args[i] = configuration.getConverterMapDirect().get(ForestDataType.AUTO);
                        } else {
                            try {
                                Constructor<?> depCons = pType.getConstructor();
                                args[i] = depCons.newInstance();
                            } catch (NoSuchMethodException e) {
                                allResolved = false;
                                break;
                            }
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

            if (parameters != null && !parameters.isEmpty()) {
                PropertyDescriptor[] descriptors = ReflectUtils.getBeanSetters(type);
                for (PropertyDescriptor descriptor : descriptors) {
                    String name = descriptor.getName();
                    // 仅对 YAML 中显式配置的属性调用 setter，防止用 null 覆写转换器默认属性（如 serializerFeature）
                    if (!parameters.containsKey(name)) {
                        continue;
                    }
                    Object value = parameters.get(name);
                    Method method = descriptor.getWriteMethod();
                    if (method != null) {
                        try {
                            method.invoke(converter, value);
                        } catch (IllegalAccessException e) {
                            throw new ForestRuntimeException("An error occurred during setting the property " + type.getName() + "." + name, e);
                        } catch (InvocationTargetException e) {
                            throw new ForestRuntimeException("An error occurred during setting the property " + type.getName() + "." + name, e);
                        }
                    }
                }
            }
            return converter;
        } catch (InstantiationException e) {
            throw new ForestRuntimeException("[Forest] Convert type '" + type.getName() + "' cannot be initialized!", e);
        } catch (IllegalAccessException e) {
            throw new ForestRuntimeException("[Forest] Convert type '" + type.getName() + "' cannot be initialized!", e);
        } catch (InvocationTargetException e) {
            throw new ForestRuntimeException("[Forest] Convert type '" + type.getName() + "' cannot be initialized!", e);
        }
    }

    public BeanDefinition registerSSLKeyStoreBean(ManagedMap<String, BeanDefinition> map, ForestSSLKeyStoreProperties sslKeyStoreProperties) {
        String id = sslKeyStoreProperties.getId();
        if (StringUtils.isBlank(id)) {
            throw new ForestRuntimeException("[Forest] Property 'id' of SSL keystore can not be empty or blank");
        }
        if (map.containsKey(id)) {
            throw new ForestRuntimeException("[Forest] Duplicate SSL keystore id '" + id + "'");
        }

        BeanDefinition beanDefinition = ForestConfigurationBeanDefinitionParser.createSSLKeyStoreBean(
                id,
                sslKeyStoreProperties.getType(),
                sslKeyStoreProperties.getFile(),
                sslKeyStoreProperties.getKeystorePass(),
                sslKeyStoreProperties.getCertPass(),
                sslKeyStoreProperties.getProtocols(),
                sslKeyStoreProperties.getCipherSuites(),
                sslKeyStoreProperties.getTrustManager(),
                sslKeyStoreProperties.getHostnameVerifier(),
                sslKeyStoreProperties.getSslSocketFactoryBuilder()
        );
        map.put(id, beanDefinition);
        return beanDefinition;
    }

    public ClassPathClientScanner registerScanner() {
        BeanDefinitionRegistry registry = (BeanDefinitionRegistry) applicationContext.getBeanFactory();
        List<String> basePackages = ForestScannerRegister.getBasePackages(registry);
        String configurationId = ForestScannerRegister.getConfigurationId(registry);

        ClassPathClientScanner scanner = new ClassPathClientScanner(configurationId, registry);
        // this check is needed in Spring 3.1
        if (resourceLoader != null) {
            scanner.setResourceLoader(resourceLoader);
        }
        if (!forestConfigurationProperties.isScanEnabled()) {
            return scanner;
        }
//        scanner.registerFilters();
        if (basePackages == null || basePackages.size() == 0) {
            return scanner;
        }
        scanner.doScan(org.springframework.util.StringUtils.toStringArray(basePackages));
        return scanner;
    }
}
