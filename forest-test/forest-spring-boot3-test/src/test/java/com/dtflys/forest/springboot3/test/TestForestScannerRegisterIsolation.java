package com.dtflys.forest.springboot3.test;

import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.springboot.annotation.ForestScan;
import com.dtflys.forest.springboot.annotation.ForestScannerRegister;
import org.junit.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.core.type.AnnotationMetadata;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证 Boot 3 ForestScannerRegister 多上下文隔离、多 @ForestScan 累加且不被默认自动装配包覆盖（回归 Gitee #IK8552），
 * 以及 ForestConfiguration.createNewConfiguration 创建独立实例。
 */
public class TestForestScannerRegisterIsolation {

    @ForestScan(basePackages = "com.example.plugin.forest")
    static class PluginAutoConfig {
    }

    @ForestScan(basePackages = "com.example.extra.forest")
    static class ExtraScanConfig {
    }

    static class PlainAutoConfig {
    }

    @Test
    public void testRegistryScopedScanPreservesExplicitPackagesRegardlessOfOrder() {
        ForestScannerRegister.cleanBackPackages();

        // 上下文 1：先触发带 @ForestScan 的配置类，再触发不带 @ForestScan 的官方 ForestAutoConfiguration
        DefaultListableBeanFactory registryA = new DefaultListableBeanFactory();
        AutoConfigurationPackages.register(registryA, "com.example.app");

        ForestScannerRegister reg1 = new ForestScannerRegister();
        reg1.setBeanFactory(registryA);
        reg1.registerBeanDefinitions(AnnotationMetadata.introspect(PluginAutoConfig.class), registryA);

        ForestScannerRegister reg2 = new ForestScannerRegister();
        reg2.setBeanFactory(registryA);
        reg2.registerBeanDefinitions(AnnotationMetadata.introspect(PlainAutoConfig.class), registryA);

        ForestScannerRegister reg3 = new ForestScannerRegister();
        reg3.setBeanFactory(registryA);
        reg3.registerBeanDefinitions(AnnotationMetadata.introspect(ExtraScanConfig.class), registryA);

        List<String> packagesA = ForestScannerRegister.getBasePackages(registryA);
        assertThat(packagesA).containsExactly("com.example.plugin.forest", "com.example.extra.forest");

        // 上下文 2（未配置 @ForestScan）：独立隔离，仅回退到自身的 AutoConfigurationPackages，不受上下文 1 污染
        DefaultListableBeanFactory registryB = new DefaultListableBeanFactory();
        AutoConfigurationPackages.register(registryB, "com.example.other");

        ForestScannerRegister regB = new ForestScannerRegister();
        regB.setBeanFactory(registryB);
        regB.registerBeanDefinitions(AnnotationMetadata.introspect(PlainAutoConfig.class), registryB);

        List<String> packagesB = ForestScannerRegister.getBasePackages(registryB);
        assertThat(packagesB).containsExactly("com.example.other");

        // 确认上下文 1 未受上下文 2 影响
        assertThat(ForestScannerRegister.getBasePackages(registryA))
                .containsExactly("com.example.plugin.forest", "com.example.extra.forest");

        ForestScannerRegister.cleanBackPackages();
    }

    @Test
    public void testCreateNewConfigurationReturnsDistinctInstances() {
        ForestConfiguration first = ForestConfiguration.createNewConfiguration("boot3IsolationTestConfig");
        ForestConfiguration second = ForestConfiguration.createNewConfiguration("boot3IsolationTestConfig");
        assertThat(first).isNotSameAs(second);
        assertThat(ForestConfiguration.configuration("boot3IsolationTestConfig")).isSameAs(second);
    }
}
