package com.dtflys.forest.config;

/**
 * Forest 全局配置自定义扩展接口（适用于 Spring Boot 自动装配或编程式定制场景）。
 *
 * @since 1.9.0
 */
@FunctionalInterface
public interface ForestConfigurationCustomizer {

    /**
     * 对 {@link ForestConfiguration} 实例执行增量定制配置。
     *
     * @param configuration Forest 全局配置实例
     */
    void customize(ForestConfiguration configuration);
}
