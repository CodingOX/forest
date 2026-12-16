package com.dtflys.forest.reflection;

import com.dtflys.forest.config.ForestConfiguration;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * @author gongjun[dt_flys@hotmail.com]
 * @since 2021-09-18 1:00
 */
public class SpringForestObjectFactory extends DefaultObjectFactory implements ApplicationContextAware {

    private ApplicationContext applicationContext;

    /**
     * 容器单例就绪标记（纯 forest-spring 场景默认 true；Spring Boot Starter 启动阶段由监听器置位）
     */
    private volatile boolean containerReady = true;

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        this.applicationContext = applicationContext;
    }

    public void setContainerReady(boolean containerReady) {
        this.containerReady = containerReady;
    }

    @Override
    public boolean isReady() {
        if (!containerReady || applicationContext == null) {
            return false;
        }
        if (applicationContext instanceof ConfigurableApplicationContext) {
            return ((ConfigurableApplicationContext) applicationContext).isActive();
        }
        return true;
    }

    /**
     * 获取Forest接口对象(Spring方式)
     * <p>适用于Forest相关接口(非请求客户端接口)和回调函数的工厂接口
     * <p>当这些类没有实例的情况下，会先实例化并缓存下来，以后再取会通过缓存获取对象
     * <p>实例化方式：通过Spring上下文获取Bean
     *
     * @param clazz Forest对象接口类
     * @param <T> Forest对象接口类泛型
     * @return Forest对象实例
     */
    @Override
    public <T> T getObject(Class<T> clazz) {
        return getObject(clazz, null);
    }

    @Override
    public <T> T getObject(Class<T> clazz, ForestConfiguration configuration) {
        if (clazz == null) {
            return null;
        }
        T bean = getObjectFromCache(clazz);
        if (bean != null) {
            return bean;
        }
        final boolean contextActive = applicationContext != null
                && (!(applicationContext instanceof ConfigurableApplicationContext)
                || ((ConfigurableApplicationContext) applicationContext).isActive());
        if (contextActive) {
            try {
                bean = applicationContext.getBean(clazz);
                if (bean != null) {
                    return bean;
                }
            } catch (NoUniqueBeanDefinitionException ex) {
                // 多 Bean 冲突直接抛出，绝不回退反射造裸实例掩盖真实 DI 错误
                throw ex;
            } catch (NoSuchBeanDefinitionException ignored) {
                // 容器内无该类型 Bean 定义时，允许回退至 DefaultObjectFactory
            } catch (BeansException ex) {
                // BeanCreationException / UnsatisfiedDependencyException / BeanCurrentlyInCreationException 等真实容器异常原样抛出
                throw ex;
            }
        }
        return super.getObject(clazz, configuration);
    }
}
