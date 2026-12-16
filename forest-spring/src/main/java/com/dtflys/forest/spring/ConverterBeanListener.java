package com.dtflys.forest.spring;

import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.converter.ForestConverter;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.utils.ForestDataType;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanCurrentlyInCreationException;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ApplicationContextEvent;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.ContextRefreshedEvent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Forest 数据类型转换器自动注入器（双锚点两阶段绑定）：
 * <ol>
 *   <li>{@link ForestConfiguration#setConverterInitializer(Runnable)} 懒回调：覆盖 {@code @PostConstruct} / {@code InitializingBean} 早期请求；</li>
 *   <li>{@link SmartInitializingSingleton#afterSingletonsInstantiated()}：在所有单例就绪后、{@code SmartLifecycle}（如 MQ 消费者）启动前完成兜底绑定；</li>
 *   <li>{@link #onApplicationEvent(ApplicationContextEvent)}：保持 v1.x 公开签名不变，仅响应本容器的 {@link ContextRefreshedEvent} 兜底，并在 {@link ContextClosedEvent} 解除回调防内存泄漏。</li>
 * </ol>
 *
 * @author caihongming
 * @version v1.0
 * @since 2021-03-30
 **/
public class ConverterBeanListener implements
        ApplicationListener<ApplicationContextEvent>,
        SmartInitializingSingleton,
        ApplicationContextAware {

    /**
     * 供 Spring Boot Starter 挂载的 YAML 声明式转换器解析回调，避免在 BeanDefinitionRegistryPostProcessor 阶段过早实例化 ObjectMapper 等容器 Bean。
     */
    public interface ConfiguredConverterResolver {
        ConfiguredResolveResult resolve(ApplicationContext applicationContext, ForestConfiguration configuration);
    }

    /**
     * YAML 声明式转换器的阶段 1 解析结果
     */
    public static final class ConfiguredResolveResult {
        private final Map<ForestDataType, ForestConverter> converters;
        private final boolean incomplete;

        public ConfiguredResolveResult(Map<ForestDataType, ForestConverter> converters, boolean incomplete) {
            this.converters = converters != null ? converters : Collections.emptyMap();
            this.incomplete = incomplete;
        }

        public Map<ForestDataType, ForestConverter> getConverters() {
            return converters;
        }

        public boolean isIncomplete() {
            return incomplete;
        }
    }

    private enum InitState {
        NOT_STARTED,
        PARTIAL,
        COMPLETED
    }

    private ForestConfiguration forestConfiguration;

    private ApplicationContext applicationContext;

    private volatile ConfiguredConverterResolver configuredConverterResolver;

    private final Object applyLock = new Object();

    private final Set<ForestDataType> beanBoundTypes = new HashSet<>();

    private final ThreadLocal<Boolean> resolving = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private volatile boolean configuredConvertersApplied = false;

    private volatile InitState state = InitState.NOT_STARTED;

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        this.applicationContext = applicationContext;
    }

    public void setConfiguredConverterResolver(ConfiguredConverterResolver configuredConverterResolver) {
        this.configuredConverterResolver = configuredConverterResolver;
    }

    /**
     * 判断转换器绑定是否已全部完成（无挂起中的延迟绑定项）
     */
    public boolean isCompleted() {
        return this.state == InitState.COMPLETED;
    }

    /**
     * 供 {@link ForestConfiguration#setConverterInitializer(Runnable)} 按需触发的无参入口
     */
    public void ensureConvertersBound() {
        ensureConvertersBound(this.applicationContext, false);
    }

    @Override
    public void afterSingletonsInstantiated() {
        // 严格早于 SmartLifecycle（RocketMQ/Kafka/RabbitMQ 消费者）与 ContextRefreshedEvent 执行
        ensureConvertersBound(this.applicationContext, false);
    }

    @Override
    public void onApplicationEvent(ApplicationContextEvent event) {
        if (event == null) {
            return;
        }
        // 严格隔离父子容器与多上下文事件，不响应其他容器的事件
        if (this.applicationContext != null && event.getApplicationContext() != this.applicationContext) {
            return;
        }
        if (event instanceof ContextClosedEvent) {
            // 容器关闭时解除 ForestConfiguration 对监听器的强引用，防止多上下文测试或热重载场景内存泄漏
            final ForestConfiguration cfg = this.forestConfiguration;
            if (cfg != null) {
                cfg.setConverterInitializer(null);
            }
            return;
        }
        if (!(event instanceof ContextRefreshedEvent)) {
            return;
        }
        ensureConvertersBound(event.getApplicationContext(), true);
    }

    /**
     * 两阶段绑定：
     * 阶段 1（完全无锁）：通过 Spring BeanFactory 解析 YAML 声明式转换器与所有非创建中的 @Bean ForestConverter；
     * 阶段 2（纯内存 applyLock，零 getBean 调用）：锁内先复查 COMPLETED 防止过期状态回退，再按「YAML -> @Bean」顺序原子提交，严格保证 @Bean > YAML > 默认优先级。
     */
    private void ensureConvertersBound(final ApplicationContext context, final boolean requireConfigurationBean) {
        if (this.state == InitState.COMPLETED) {
            return;
        }
        if (Boolean.TRUE.equals(this.resolving.get())) {
            return;
        }
        final ApplicationContext targetContext = context != null ? context : this.applicationContext;
        if (targetContext == null) {
            return;
        }
        this.resolving.set(Boolean.TRUE);
        try {
            ForestConfiguration targetConfig = this.forestConfiguration;
            if (targetConfig == null) {
                try {
                    targetConfig = targetContext.getBean(ForestConfiguration.class);
                } catch (Exception ignored) {
                    if (requireConfigurationBean) {
                        throw new ForestRuntimeException("property forestConfiguration undefined", ignored);
                    }
                    return;
                }
            }

            // 阶段 1a：无锁解析 YAML 声明式转换器（若尚未全部落位）
            ConfiguredResolveResult yamlResult = null;
            final ConfiguredConverterResolver resolver = this.configuredConverterResolver;
            if (!this.configuredConvertersApplied && resolver != null) {
                yamlResult = resolver.resolve(targetContext, targetConfig);
            }

            // 阶段 1b：无锁发现并解析 Spring 容器中的 @Bean ForestConverter（跳过正在创建中的 Bean，防循环依赖）
            final List<ForestConverter> resolvedBeans = new ArrayList<>();
            boolean beansIncomplete = false;
            final ConfigurableListableBeanFactory beanFactory = extractBeanFactory(targetContext);
            if (beanFactory != null) {
                final String[] beanNames = beanFactory.getBeanNamesForType(ForestConverter.class, true, false);
                for (final String beanName : beanNames) {
                    if (beanFactory.isCurrentlyInCreation(beanName)) {
                        beansIncomplete = true;
                        continue;
                    }
                    try {
                        final ForestConverter converter = beanFactory.getBean(beanName, ForestConverter.class);
                        if (converter != null && converter.getDataType() != null) {
                            resolvedBeans.add(converter);
                        }
                    } catch (BeanCurrentlyInCreationException ignored) {
                        // 工厂配置类或依赖链仍在创建中时标记为未完结，留待后续或 afterSingletonsInstantiated 补齐
                        beansIncomplete = true;
                    }
                }
            } else {
                final Map<String, ForestConverter> forestConverterMap = targetContext.getBeansOfType(ForestConverter.class);
                for (final ForestConverter forestConverter : forestConverterMap.values()) {
                    if (forestConverter != null && forestConverter.getDataType() != null) {
                        resolvedBeans.add(forestConverter);
                    }
                }
            }

            // 阶段 2：纯内存锁内原子提交（不调用 Spring getBean，彻底消除与 Spring singletonObjects 锁的死锁风险）
            synchronized (this.applyLock) {
                if (this.state == InitState.COMPLETED) {
                    return;
                }
                if (!this.configuredConvertersApplied) {
                    if (resolver == null) {
                        this.configuredConvertersApplied = true;
                    } else if (yamlResult != null) {
                        for (final Map.Entry<ForestDataType, ForestConverter> entry : yamlResult.getConverters().entrySet()) {
                            final ForestDataType dt = entry.getKey();
                            final ForestConverter conv = entry.getValue();
                            // 绝不用 YAML 转换器覆盖已绑定的 @Bean ForestConverter
                            if (dt != null && conv != null && !this.beanBoundTypes.contains(dt)) {
                                targetConfig.putConverterDirect(dt, conv);
                            }
                        }
                        if (!yamlResult.isIncomplete()) {
                            this.configuredConvertersApplied = true;
                        }
                    }
                }
                for (final ForestConverter bean : resolvedBeans) {
                    final ForestDataType dt = bean.getDataType();
                    if (dt != null) {
                        targetConfig.putConverterDirect(dt, bean);
                        this.beanBoundTypes.add(dt);
                    }
                }
                if (this.configuredConvertersApplied && !beansIncomplete) {
                    this.state = InitState.COMPLETED;
                    targetConfig.setConverterInitializer(null);
                } else {
                    this.state = InitState.PARTIAL;
                }
            }
        } finally {
            this.resolving.remove();
        }
    }

    private static ConfigurableListableBeanFactory extractBeanFactory(final ApplicationContext context) {
        if (context instanceof ConfigurableApplicationContext) {
            return ((ConfigurableApplicationContext) context).getBeanFactory();
        }
        try {
            if (context.getAutowireCapableBeanFactory() instanceof ConfigurableListableBeanFactory) {
                return (ConfigurableListableBeanFactory) context.getAutowireCapableBeanFactory();
            }
        } catch (IllegalStateException ignored) {
        }
        return null;
    }

    public ForestConfiguration getForestConfiguration() {
        return forestConfiguration;
    }

    public void setForestConfiguration(ForestConfiguration forestConfiguration) {
        this.forestConfiguration = forestConfiguration;
    }
}
