package com.dtflys.forest.mock;

/**
 * 标记依赖公网 / 外部在线服务的历史集成测试分组。
 *
 * <p>配合 JUnit 4 {@code @Category(OnlineTest.class)} 与 Maven Surefire 的
 * {@code excludedGroups} 使用，使默认离线回归门禁排除公网依赖用例，避免外网波动导致 CI 误报；
 * 如需显式执行在线用例，可在命令行传入 {@code -Dsurefire.excludedGroups=} 覆盖。</p>
 */
public interface OnlineTest {
}
