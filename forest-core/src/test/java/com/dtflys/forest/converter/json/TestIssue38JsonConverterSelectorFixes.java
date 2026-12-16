package com.dtflys.forest.converter.json;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.converter.auto.DefaultAutoConverter;
import com.dtflys.forest.utils.ForestDataType;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #38 Core 离线单测：验证 JSONConverterSelector 多实现探测、保持原选择优先级、
 * select() 纯净无副作用，以及默认选中实际生效时输出一次性 WARN 与显式指定消警。
 */
public class TestIssue38JsonConverterSelectorFixes {

    private Logger selectorLogger;
    private ListAppender<ILoggingEvent> appender;

    @Before
    public void setUp() {
        JSONConverterSelector.resetMultiImplWarnedForTest();
        selectorLogger = (Logger) LoggerFactory.getLogger(JSONConverterSelector.class);
        appender = new ListAppender<>();
        appender.start();
        selectorLogger.addAppender(appender);
    }

    @After
    public void tearDown() {
        if (selectorLogger != null && appender != null) {
            selectorLogger.detachAppender(appender);
            appender.stop();
        }
        JSONConverterSelector.resetMultiImplWarnedForTest();
    }

    private List<ILoggingEvent> warnEvents() {
        return appender.list.stream()
                .filter(e -> Level.WARN.equals(e.getLevel()))
                .collect(Collectors.toList());
    }

    @Test
    public void testSingleImplementationProducesNoWarn() throws Throwable {
        JSONConverterSelector spy = Mockito.spy(new JSONConverterSelector());
        Mockito.when(spy.checkFastJSON2Class()).thenThrow(new ClassNotFoundException("fastjson2"));
        Mockito.when(spy.checkFastJSONClass()).thenThrow(new ClassNotFoundException("fastjson"));
        Mockito.when(spy.checkGsonClass()).thenThrow(new ClassNotFoundException("gson"));

        ForestJsonConverter selected = spy.select();
        assertThat(selected).isInstanceOf(ForestJacksonConverter.class);
        assertThat(spy.detectAvailableConverterNames()).containsExactly("Jackson");

        spy.warnIfMultipleAvailable(selected);
        assertThat(warnEvents()).isEmpty();
    }

    @Test
    public void testSelectIsPureAndWarnIsEmittedOnceWhenMultipleAvailable() {
        JSONConverterSelector selector = new JSONConverterSelector();
        List<String> available = selector.detectAvailableConverterNames();
        assertThat(available).contains("Fastjson2", "Jackson");

        // select() 自身不直接刷 WARN
        ForestJsonConverter first = selector.select();
        assertThat(first).isInstanceOf(ForestFastjson2Converter.class);
        assertThat(warnEvents()).isEmpty();

        // 默认生效检测点仅输出一次 WARN，重复调用不再重复输出
        selector.warnIfMultipleAvailable(first);
        selector.warnIfMultipleAvailable(first);
        new JSONConverterSelector().warnIfMultipleAvailable(first);

        List<ILoggingEvent> warns = warnEvents();
        assertThat(warns).hasSize(1);
        String msg = warns.get(0).getFormattedMessage();
        assertThat(msg)
                .contains("Fastjson2")
                .contains("Jackson")
                .contains("forest.converters.json.type")
                .contains("ForestJsonConverter")
                .contains("setJsonConverter");
    }

    @Test
    public void testExplicitSetJsonConverterSuppressesWarning() {
        ForestConfiguration config = ForestConfiguration.createConfiguration();
        // createConfiguration() 阶段尚未触发使用，不提前打 WARN
        assertThat(warnEvents()).isEmpty();

        // 显式指定 JSON 转换器后使用，不输出多实现冲突 WARN
        config.setJsonConverter(new ForestJacksonConverter());
        assertThat(config.getJsonConverter()).isInstanceOf(ForestJacksonConverter.class);
        assertThat(config.getConverter(ForestDataType.JSON)).isInstanceOf(ForestJacksonConverter.class);
        assertThat(warnEvents()).isEmpty();
    }

    @Test
    public void testDeferredInitializerSuppressesPrematureWarningUntilExplicitOverrideFinishes() {
        ForestConfiguration config = ForestConfiguration.createConfiguration();
        config.setConverterInitializer(() -> {
            config.putConverterDirect(ForestDataType.JSON, new ForestJacksonConverter());
            config.setConverterInitializer(null);
        });

        assertThat(config.getJsonConverter()).isInstanceOf(ForestJacksonConverter.class);
        assertThat(warnEvents()).isEmpty();
    }

    @Test
    public void testDefaultJsonUsageViaAutoConverterEmitsSingleWarning() throws Exception {
        ForestConfiguration config = ForestConfiguration.createConfiguration();
        // 通过 DefaultAutoConverter 读取 JSON（Object.class + 合法 JSON 走 getConverterMap）也会触发一次提示
        DefaultAutoConverter autoConverter = (DefaultAutoConverter) config.getConverter(ForestDataType.AUTO);
        Object parsed = autoConverter.convertToJavaObject("{\"k\":\"v\"}", Object.class);
        assertThat(parsed).isNotNull();
        assertThat(warnEvents()).hasSize(1);

        // 后续再次调用 getJsonConverter 不再重复告警，且字段已清空
        Field f = ForestConfiguration.class.getDeclaredField("autoSelectedJsonConverter");
        f.setAccessible(true);
        assertThat(f.get(config)).isNull();
        assertThat(config.getJsonConverter()).isNotNull();
        assertThat(warnEvents()).hasSize(1);
    }
}
