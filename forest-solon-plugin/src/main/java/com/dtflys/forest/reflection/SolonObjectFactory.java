package com.dtflys.forest.reflection;

import com.dtflys.forest.config.ForestConfiguration;
import org.noear.solon.core.AppContext;

/**
 * @author noear
 * @since 1.11
 */
public class SolonObjectFactory extends DefaultObjectFactory{
    final AppContext context;
    private volatile boolean containerReady = true;

    public SolonObjectFactory(AppContext context){
        this.context = context;
    }

    public void setContainerReady(boolean containerReady) {
        this.containerReady = containerReady;
    }

    @Override
    public boolean isReady() {
        return containerReady && context != null;
    }

    public AppContext getAppContext() {
        return context;
    }

    /**
     * 仅从 Solon 容器查找已注册的 Bean（容器内不存在时返回 null，不新建裸实例）
     */
    public <T> T getBeanIfPresent(Class<T> clazz) {
        if (context == null || clazz == null) {
            return null;
        }
        return context.getBean(clazz);
    }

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
        if (context != null) {
            // 先查容器内已注册 Bean；容器无注册时按策略尝试 getBeanOrNew（仅当存在无参构造时可成功）
            bean = context.getBean(clazz);
            if (bean != null) {
                return bean;
            }
            try {
                bean = context.getBeanOrNew(clazz);
            } catch (Throwable ignored) {
            }
            if (bean != null) {
                return bean;
            }
        }
        return super.getObject(clazz, configuration);
    }
}
