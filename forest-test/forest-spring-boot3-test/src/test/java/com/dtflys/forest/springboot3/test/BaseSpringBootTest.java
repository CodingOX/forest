package com.dtflys.forest.springboot3.test;

import com.dtflys.forest.springboot.annotation.ForestScannerRegister;
import org.junit.AfterClass;
import org.junit.BeforeClass;

public class BaseSpringBootTest {

    // 测试类启动前后均清理静态扫描包，避免跨测试类复用 JVM 时残留上游包路径
    @BeforeClass
    @AfterClass
    public static void cleanup() {
        ForestScannerRegister.cleanBackPackages();
    }


}
