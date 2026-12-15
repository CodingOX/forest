package com.dtflys.spring.test;

import com.dtflys.forest.utils.ClientFactoryBeanUtils;
import org.junit.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.support.GenericBeanDefinition;

import static org.junit.Assert.assertEquals;

/**
 * 验证 Forest ClientFactoryBean 注册时标记为 ROLE_INFRASTRUCTURE，避免触发 BeanPostProcessor 自动代理警告。
 */
public class ClientFactoryBeanRoleTest {

    @Test
    public void setupClientFactoryBeanSetsInfrastructureRole() {
        GenericBeanDefinition definition = new GenericBeanDefinition();
        ClientFactoryBeanUtils.setupClientFactoryBean(definition, "forestConfiguration", "com.example.DemoClient");
        assertEquals(BeanDefinition.ROLE_INFRASTRUCTURE, definition.getRole());
    }
}
