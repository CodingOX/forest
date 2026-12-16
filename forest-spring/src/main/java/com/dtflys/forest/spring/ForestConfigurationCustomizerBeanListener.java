package com.dtflys.forest.spring;

import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.config.ForestConfigurationCustomizer;
import com.dtflys.forest.exceptions.ForestRuntimeException;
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

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * Forest 全局配置自定义扩展执行器（双锚点机制 + 顺序完整保证）：
 * <ol>
 *   <li>{@link ForestConfiguration#setConfigurationCustomizerInitializer(Runnable)} 懒回调：覆盖 {@code ClientFactoryBean.getObject()} 与 {@code @PostConstruct} 早期代理/请求构建；</li>
 *   <li>{@link SmartInitializingSingleton#afterSingletonsInstantiated()} 与同上下文 {@link ContextRefreshedEvent}：在容器完成初始化前兜底执行并解除回调；</li>
 *   <li>{@link ContextClosedEvent}：容器关闭时解除 {@link ForestConfiguration} 对本监听器的强引用，防止多上下文测试或热重载泄漏。</li>
 * </ol>
 *
 * @since 1.9.0
 */
public class ForestConfigurationCustomizerBeanListener implements
        ApplicationListener<ApplicationContextEvent>,
        SmartInitializingSingleton,
        ApplicationContextAware {

    private enum InitState {
        NOT_STARTED,
        COMPLETED
    }

    private ForestConfiguration forestConfiguration;

    private ConverterBeanListener converterBeanListener;

    private ForestLogHandlerBeanListener logHandlerBeanListener;

    private ApplicationContext applicationContext;

    private final AtomicBoolean executing = new AtomicBoolean(false);

    private final ThreadLocal<Boolean> applying = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private volatile InitState state = InitState.NOT_STARTED;

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        this.applicationContext = applicationContext;
    }

    /**
     * 供 {@link ForestConfiguration#setConfigurationCustomizerInitializer(Runnable)} 触发的懒回调入口
     */
    public void ensureCustomizersApplied() {
        ensureCustomizersApplied(false);
    }

    @Override
    public void afterSingletonsInstantiated() {
        ensureCustomizersApplied(true);
    }

    @Override
    public void onApplicationEvent(ApplicationContextEvent event) {
        if (event == null) {
            return;
        }
        // 严格隔离父子容器与多上下文事件
        if (this.applicationContext != null && event.getApplicationContext() != this.applicationContext) {
            return;
        }
        if (event instanceof ContextClosedEvent) {
            final ForestConfiguration cfg = this.forestConfiguration;
            if (cfg != null) {
                cfg.setConfigurationCustomizerInitializer(null);
            }
            return;
        }
        if (event instanceof ContextRefreshedEvent) {
            ensureCustomizersApplied(true);
        }
    }

    private void ensureCustomizersApplied(final boolean finalPhase) {
        if (this.state == InitState.COMPLETED) {
            return;
        }
        if (Boolean.TRUE.equals(this.applying.get())) {
            throw new ForestRuntimeException(
                    "[Forest] Reentrant or circular Forest client/request initialization detected while applying "
                    + "ForestConfigurationCustomizer beans. Avoid eager Forest client injection inside a "
                    + "ForestConfigurationCustomizer or ForestConverter; inject ObjectProvider<T> instead.");
        }
        final ApplicationContext targetContext = this.applicationContext;
        if (targetContext == null) {
            return;
        }
        final ForestConfiguration targetConfig = resolveConfiguration(targetContext);
        if (targetConfig == null) {
            return;
        }
        if (targetConfig.getConfigurationCustomizerInitializer() == null && !finalPhase) {
            this.state = InitState.COMPLETED;
            return;
        }

        final ConfigurableListableBeanFactory beanFactory = extractBeanFactory(targetContext);
        if (!this.executing.compareAndSet(false, true)) {
            if (this.state == InitState.COMPLETED) {
                return;
            }
            // 非阻塞并发门禁：有未完成 Customizer 正在另一线程执行时拒绝继续构造未定制代理/请求
            throw new ForestRuntimeException(
                    "[Forest] Concurrent Forest client/request initialization attempted while "
                    + "ForestConfigurationCustomizer beans are still executing on another thread.");
        }

        this.applying.set(Boolean.TRUE);
        try {
            if (this.state == InitState.COMPLETED) {
                return;
            }

            // 若容器中未注册任何 ForestConfigurationCustomizer，立即完成并解除回调（不干扰其他 Bean 初始化）
            final String[] customizerNames = beanFactory != null
                    ? beanFactory.getBeanNamesForType(ForestConfigurationCustomizer.class, true, false)
                    : null;
            if (customizerNames != null && customizerNames.length == 0) {
                this.state = InitState.COMPLETED;
                targetConfig.setConfigurationCustomizerInitializer(null);
                return;
            }

            // 先完成转换器与日志处理器绑定，避免其后补绑定反向覆写 Customizer 的编程式设置
            if (this.converterBeanListener != null) {
                this.converterBeanListener.ensureConvertersBound();
                if (!this.converterBeanListener.isCompleted()) {
                    throw new ForestRuntimeException(
                            "[Forest] Cannot apply ForestConfigurationCustomizer before ForestConverter beans finish "
                            + "initialization (possible circular dependency with a Forest client; use ObjectProvider instead).");
                }
            }
            if (this.logHandlerBeanListener != null) {
                this.logHandlerBeanListener.ensureLogHandlerBound();
            }

            // 无锁校验所有 Customizer Bean 未处于创建中，防止局部跳过导致 @Order 全局顺序颠倒
            if (beanFactory != null && customizerNames != null) {
                for (final String beanName : customizerNames) {
                    if (beanFactory.isCurrentlyInCreation(beanName)) {
                        throw new ForestRuntimeException(
                                "[Forest] Circular dependency detected: ForestConfigurationCustomizer bean '"
                                + beanName + "' is currently in creation when initializing a Forest client/request. "
                                + "Use ObjectProvider<T> or decouple the customizer bean.");
                    }
                }
            }

            // 使用 Spring FactoryAware 顺序流收齐全部 Customizer（支持 @Order / Ordered / @Bean 方法注解）
            final List<ForestConfigurationCustomizer> customizers;
            try {
                customizers = targetContext.getBeanProvider(ForestConfigurationCustomizer.class)
                        .orderedStream()
                        .collect(Collectors.toList());
            } catch (BeanCurrentlyInCreationException e) {
                throw new ForestRuntimeException(
                        "[Forest] Cannot resolve ForestConfigurationCustomizer beans due to circular dependency "
                        + "(consider making @Bean ForestConfigurationCustomizer static or injecting ObjectProvider<T>): "
                        + e.getMessage(), e);
            }

            for (final ForestConfigurationCustomizer customizer : customizers) {
                if (customizer != null) {
                    customizer.customize(targetConfig);
                }
            }

            this.state = InitState.COMPLETED;
            targetConfig.setConfigurationCustomizerInitializer(null);
        } finally {
            this.applying.remove();
            this.executing.set(false);
        }
    }

    private ForestConfiguration resolveConfiguration(final ApplicationContext context) {
        if (this.forestConfiguration != null) {
            return this.forestConfiguration;
        }
        try {
            return context.getBean(ForestConfiguration.class);
        } catch (Exception ignored) {
            return null;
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

    public ConverterBeanListener getConverterBeanListener() {
        return converterBeanListener;
    }

    public void setConverterBeanListener(ConverterBeanListener converterBeanListener) {
        this.converterBeanListener = converterBeanListener;
    }

    public ForestLogHandlerBeanListener getLogHandlerBeanListener() {
        return logHandlerBeanListener;
    }

    public void setLogHandlerBeanListener(ForestLogHandlerBeanListener logHandlerBeanListener) {
        this.logHandlerBeanListener = logHandlerBeanListener;
    }
}
