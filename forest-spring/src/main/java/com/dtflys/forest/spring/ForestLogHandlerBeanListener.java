package com.dtflys.forest.spring;

import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.logging.DefaultLogHandler;
import com.dtflys.forest.logging.ForestLogHandler;
import com.dtflys.forest.logging.ForestLogger;
import com.dtflys.forest.reflection.SpringForestObjectFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanCurrentlyInCreationException;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ApplicationContextEvent;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.ContextRefreshedEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * Forest 日志处理器延迟绑定监听器（双锚点机制）：
 * <ol>
 *   <li>{@link ForestConfiguration#setLogHandlerInitializer(Runnable)} 懒回调：覆盖 {@code @PostConstruct} / {@code InitializingBean} 早期日志读取；</li>
 *   <li>{@link SmartInitializingSingleton#afterSingletonsInstantiated()} 与 {@link ContextRefreshedEvent}：在容器单例全部就绪后完成解析与绑定；</li>
 *   <li>{@link ContextClosedEvent}：容器关闭时解除 {@link ForestConfiguration} 对本监听器的强引用，防止多上下文测试或热重载泄漏。</li>
 * </ol>
 */
public class ForestLogHandlerBeanListener implements
        ApplicationListener<ApplicationContextEvent>,
        SmartInitializingSingleton,
        ApplicationContextAware {

    private static final ForestLogger log = ForestLogger.getLogger(ForestLogHandlerBeanListener.class);

    private enum InitState {
        NOT_STARTED,
        PARTIAL,
        COMPLETED
    }

    private ForestConfiguration forestConfiguration;

    private SpringForestObjectFactory forestObjectFactory;

    private Class<? extends ForestLogHandler> configuredLogHandlerClass;

    private ApplicationContext applicationContext;

    private final Object applyLock = new Object();

    private final ThreadLocal<Boolean> resolving = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private volatile InitState state = InitState.NOT_STARTED;

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        this.applicationContext = applicationContext;
    }

    /**
     * 供 {@link ForestConfiguration#setLogHandlerInitializer(Runnable)} 触发的懒绑定入口
     */
    public void ensureLogHandlerBound() {
        ensureLogHandlerBound(this.applicationContext, false);
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (forestObjectFactory != null) {
            forestObjectFactory.setContainerReady(true);
        }
        ensureLogHandlerBound(this.applicationContext, true);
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
                cfg.setLogHandlerInitializer(null);
            }
            return;
        }
        if (!(event instanceof ContextRefreshedEvent)) {
            return;
        }
        if (forestObjectFactory != null) {
            forestObjectFactory.setContainerReady(true);
        }
        ensureLogHandlerBound(event.getApplicationContext(), true);
    }

    private void ensureLogHandlerBound(final ApplicationContext context, final boolean containerReadyNow) {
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
        final ForestConfiguration targetConfig = this.forestConfiguration;
        if (targetConfig == null) {
            return;
        }
        if (targetConfig.getLogHandlerInitializer() == null) {
            this.state = InitState.COMPLETED;
            return;
        }

        this.resolving.set(Boolean.TRUE);
        try {
            final ConfigurableListableBeanFactory beanFactory = extractBeanFactory(targetContext);
            final ResolveResult result = resolveLogHandler(targetContext, beanFactory, targetConfig, containerReadyNow);

            synchronized (this.applyLock) {
                if (this.state == InitState.COMPLETED) {
                    return;
                }
                if (targetConfig.getLogHandlerInitializer() == null) {
                    this.state = InitState.COMPLETED;
                    return;
                }
                if (result.incomplete && !containerReadyNow) {
                    this.state = InitState.PARTIAL;
                    return;
                }
                // 原子发布：仅当未被用户显式 setLogHandler(...) 抢先置空回调时才生效
                targetConfig.applyResolvedLogHandler(result.handler);
                this.state = InitState.COMPLETED;
            }
        } finally {
            this.resolving.remove();
        }
    }

    private ResolveResult resolveLogHandler(
            final ApplicationContext context,
            final ConfigurableListableBeanFactory beanFactory,
            final ForestConfiguration config,
            final boolean containerReadyNow) {
        final Class<? extends ForestLogHandler> targetClass = this.configuredLogHandlerClass;
        final boolean hasExplicitCustomClass = targetClass != null && targetClass != DefaultLogHandler.class;

        if (hasExplicitCustomClass) {
            if (beanFactory != null) {
                final String[] candidateNames = beanFactory.getBeanNamesForType(targetClass, true, false);
                if (candidateNames.length > 0) {
                    for (String candidateName : candidateNames) {
                        if (beanFactory.isCurrentlyInCreation(candidateName)) {
                            return new ResolveResult(null, true);
                        }
                    }
                    try {
                        final ForestLogHandler bean = context.getBean(targetClass);
                        return new ResolveResult(bean, false);
                    } catch (BeanCurrentlyInCreationException e) {
                        return new ResolveResult(null, true);
                    } catch (NoUniqueBeanDefinitionException e) {
                        throw e;
                    }
                }
            } else {
                try {
                    final ForestLogHandler bean = context.getBean(targetClass);
                    return new ResolveResult(bean, false);
                } catch (BeanCurrentlyInCreationException e) {
                    return new ResolveResult(null, true);
                } catch (NoUniqueBeanDefinitionException e) {
                    throw e;
                } catch (BeansException ignored) {
                }
            }
            // 容器未注册该类型的 Bean，回退对象工厂按需构造（注意若此时容器尚未就绪且非最终阶段，推迟至就绪）
            if (!containerReadyNow) {
                return new ResolveResult(null, true);
            }
            return new ResolveResult(config.getForestObjectFactory().getObject(targetClass, config), false);
        }

        // 未显式配置自定义类时：尝试从 Spring 容器自动发现唯一自定义 ForestLogHandler Bean（支持 @Primary 消歧）
        if (beanFactory != null) {
            final String[] allNames = beanFactory.getBeanNamesForType(ForestLogHandler.class, true, false);
            final List<String> customNames = new ArrayList<>();
            for (String beanName : allNames) {
                final Class<?> beanType = beanFactory.getType(beanName);
                if (beanType != null && beanType == DefaultLogHandler.class) {
                    continue;
                }
                customNames.add(beanName);
            }
            if (customNames.isEmpty()) {
                return new ResolveResult(null, !containerReadyNow);
            }
            for (String beanName : customNames) {
                if (beanFactory.isCurrentlyInCreation(beanName)) {
                    return new ResolveResult(null, true);
                }
            }
            if (customNames.size() == 1) {
                try {
                    return new ResolveResult(beanFactory.getBean(customNames.get(0), ForestLogHandler.class), false);
                } catch (BeanCurrentlyInCreationException e) {
                    return new ResolveResult(null, true);
                }
            }
            // 多候选时检查 @Primary 唯一标定
            final List<String> primaryNames = new ArrayList<>();
            for (String beanName : customNames) {
                if (beanFactory.containsBeanDefinition(beanName)) {
                    final BeanDefinition bd = beanFactory.getBeanDefinition(beanName);
                    if (bd.isPrimary()) {
                        primaryNames.add(beanName);
                    }
                }
            }
            if (primaryNames.size() == 1) {
                try {
                    return new ResolveResult(beanFactory.getBean(primaryNames.get(0), ForestLogHandler.class), false);
                } catch (BeanCurrentlyInCreationException e) {
                    return new ResolveResult(null, true);
                }
            }
            if (!containerReadyNow) {
                return new ResolveResult(null, true);
            }
            log.warn("[Forest] Multiple custom ForestLogHandler beans found (" + customNames
                    + ") without a unique @Primary bean; keeping DefaultLogHandler.");
            return new ResolveResult(null, false);
        }
        return new ResolveResult(null, !containerReadyNow);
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

    private static final class ResolveResult {
        private final ForestLogHandler handler;
        private final boolean incomplete;

        private ResolveResult(ForestLogHandler handler, boolean incomplete) {
            this.handler = handler;
            this.incomplete = incomplete;
        }
    }

    public ForestConfiguration getForestConfiguration() {
        return forestConfiguration;
    }

    public void setForestConfiguration(ForestConfiguration forestConfiguration) {
        this.forestConfiguration = forestConfiguration;
    }

    public SpringForestObjectFactory getForestObjectFactory() {
        return forestObjectFactory;
    }

    public void setForestObjectFactory(SpringForestObjectFactory forestObjectFactory) {
        this.forestObjectFactory = forestObjectFactory;
    }

    public Class<? extends ForestLogHandler> getConfiguredLogHandlerClass() {
        return configuredLogHandlerClass;
    }

    public void setConfiguredLogHandlerClass(Class<? extends ForestLogHandler> configuredLogHandlerClass) {
        this.configuredLogHandlerClass = configuredLogHandlerClass;
    }
}
