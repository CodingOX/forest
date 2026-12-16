package com.dtflys.forest.springboot.annotation;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.context.EnvironmentAware;
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar;
import org.springframework.core.annotation.AnnotationAttributes;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.util.ClassUtils;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * @author guihuo   (E-mail:1620657419@qq.com)
 * @since 2018-09-25 11:59
 */
public class ForestScannerRegister implements BeanFactoryAware, EnvironmentAware, ImportBeanDefinitionRegistrar {

    /**
     * 按 BeanDefinitionRegistry 隔离每个 Spring 上下文的扫描配置，既消除多上下文串扰，
     * 又保证同上下文内多个 @ForestScan 累加且不会被 ForestAutoConfiguration 默认回退覆盖。
     */
    private static final class ScanMetadata {
        private final Set<String> explicitPackages = new LinkedHashSet<>();
        private final Set<String> fallbackPackages = new LinkedHashSet<>();
        private String configurationId;

        private synchronized List<String> resolveBasePackages() {
            if (!explicitPackages.isEmpty()) {
                return new ArrayList<>(explicitPackages);
            }
            return new ArrayList<>(fallbackPackages);
        }
    }

    private static final Map<BeanDefinitionRegistry, ScanMetadata> REGISTRY_SCANS =
            Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * 所要扫描的所有包名（保留静态视图以维持 v1.x 向后兼容）
     */
    private static List<String> basePackages = new ArrayList<>();

    /**
     * Forest全局配置ID（保留静态视图以维持 v1.x 向后兼容）
     */
    private static String configurationId;

    private BeanFactory beanFactory;

    private Environment environment;

    @Override
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        if (environment != null && !environment.getProperty("forest.enabled", Boolean.class, true)) {
            return;
        }
        final ScanMetadata metadata;
        synchronized (REGISTRY_SCANS) {
            metadata = REGISTRY_SCANS.computeIfAbsent(registry, key -> new ScanMetadata());
        }
        final Map<String, Object> annotationAttributes = importingClassMetadata.getAnnotationAttributes(ForestScan.class.getName());
        synchronized (metadata) {
            // 先累加 @ForestScan 注解中显式声明的包
            if (annotationAttributes != null) {
                AnnotationAttributes annoAttrs = AnnotationAttributes.fromMap(annotationAttributes);
                for (String pkg : annoAttrs.getStringArray("value")) {
                    if (StringUtils.hasText(pkg)) {
                        metadata.explicitPackages.add(pkg);
                    }
                }

                for (String pkg : annoAttrs.getStringArray("basePackages")) {
                    if (StringUtils.hasText(pkg)) {
                        metadata.explicitPackages.add(pkg);
                    }
                }

                for (Class<?> clazz : annoAttrs.getClassArray("basePackageClasses")) {
                    metadata.explicitPackages.add(ClassUtils.getPackageName(clazz));
                }

                final String configId = annoAttrs.getString("configuration");
                if (StringUtils.hasText(configId)) {
                    metadata.configurationId = configId;
                }
            }

            // 记录自动装配默认包作为兜底（仅当当前上下文不存在任何显式 @ForestScan 包时生效）
            if (metadata.fallbackPackages.isEmpty() && beanFactory != null && AutoConfigurationPackages.has(beanFactory)) {
                metadata.fallbackPackages.addAll(AutoConfigurationPackages.get(beanFactory));
            }
        }
        basePackages = metadata.resolveBasePackages();
        configurationId = metadata.configurationId;
    }

    @Override
    public void setBeanFactory(BeanFactory beanFactory) throws BeansException {
        this.beanFactory = beanFactory;
    }

    /**
     * 获取指定 Spring 上下文需要扫描的所有包名
     */
    public static List<String> getBasePackages(BeanDefinitionRegistry registry) {
        if (registry != null) {
            final ScanMetadata metadata = REGISTRY_SCANS.get(registry);
            if (metadata != null) {
                return metadata.resolveBasePackages();
            }
        }
        return basePackages;
    }

    /**
     * 获取指定 Spring 上下文的 Forest 全局配置 ID
     */
    public static String getConfigurationId(BeanDefinitionRegistry registry) {
        if (registry != null) {
            final ScanMetadata metadata = REGISTRY_SCANS.get(registry);
            if (metadata != null) {
                return metadata.configurationId;
            }
        }
        return configurationId;
    }

    /**
     * 获取所要扫描的所有包名
     *
     * @return 包名字符串列表
     */
    public static List<String> getBasePackages() {
        return basePackages;
    }


    /**
     * 清空扫描的包名
     */
    public static void cleanBackPackages() {
        basePackages.clear();
        configurationId = null;
        REGISTRY_SCANS.clear();
    }


    /**
     * 获取Forest全局配置ID
     *
     * @return Forest全局配置ID字符串
     */
    public static String getConfigurationId() {
        return configurationId;
    }
}
