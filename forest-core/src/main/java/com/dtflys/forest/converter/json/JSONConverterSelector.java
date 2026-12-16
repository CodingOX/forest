/*
 * The MIT License (MIT)
 *
 * Copyright (c) 2016 Jun Gong
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package com.dtflys.forest.converter.json;

import com.dtflys.forest.logging.ForestLogger;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * JSON转换器选择策略
 * 此类负责选择对应的可用JSON转转器供Forest使用
 *
 * @author gongjun[dt_flys@hotmail.com]
 * @since 2017-05-08 22:21
 */
public class JSONConverterSelector implements Serializable {

    private static final ForestLogger log = ForestLogger.getLogger(JSONConverterSelector.class);

    private static final AtomicBoolean MULTI_IMPL_WARNED = new AtomicBoolean(false);

    private static JSONConverterSelector instance;

    private ForestJsonConverter cachedJsonConverter;

    public static JSONConverterSelector getInstance() {
        if (instance != null) {
            return instance;
        }
        instance = new JSONConverterSelector();
        return instance;
    }


    /**
     * 检测FastJSON相关类型
     *
     * @return FastJSON相关类型
     * @throws Throwable 找不到类型时抛出的异常
     */
    public Class checkFastJSONClass() throws Throwable {
        return Class.forName("com.alibaba.fastjson.JSON");
    }

    /**
     * 检测FastJSON2相关类型
     *
     * @return FastJSON2相关类型
     * @throws Throwable 找不到类型时抛出的异常
     */
    public Class checkFastJSON2Class() throws Throwable {
        return Class.forName("com.alibaba.fastjson2.JSON");
    }


    /**
     * 检测Jaskon相关类型
     *
     * @return Jaskon相关类型
     * @throws Throwable 找不到类型时抛出的异常
     */
    public Class checkJacsonClass() throws Throwable {
        return Class.forName("com.fasterxml.jackson.databind.ObjectMapper");
    }

    /**
     * 检测Gson相关类型
     *
     * @return Gson相关类型
     * @throws Throwable 找不到类型时抛出的异常
     */
    public Class checkGsonClass() throws Throwable {
        return Class.forName("com.google.gson.JsonParser");
    }

    /**
     * 选择Forest的JSON转换器
     * <p>从FastJson、Jackson以及Gson中动态选择一个可用的JSON转换器</p>
     *
     * @return Forest的JSON转换器，{@link ForestJsonConverter}接口实例
     */
    public ForestJsonConverter select() {
        if (cachedJsonConverter != null) {
            return cachedJsonConverter;
        }
        try {
            checkFastJSON2Class();
            cachedJsonConverter = new ForestFastjson2Converter();
            return cachedJsonConverter;
        } catch (Throwable e) {
        }
        try {
            checkFastJSONClass();
            cachedJsonConverter = new ForestFastjsonConverter();
            return cachedJsonConverter;
        } catch (Throwable e) {
        }
        try {
            checkJacsonClass();
            cachedJsonConverter = new ForestJacksonConverter();
            return cachedJsonConverter;
        } catch (Throwable e1) {
        }
        try {
            checkGsonClass();
            cachedJsonConverter = new ForestGsonConverter();
        } catch (Throwable e) {
        }
        return cachedJsonConverter;
    }

    /**
     * 探测当前类路径上所有可用的 JSON 实现名称（按默认选择优先级排序）
     *
     * @return 可用 JSON 实现名称列表
     */
    public List<String> detectAvailableConverterNames() {
        final List<String> available = new ArrayList<>(4);
        try {
            checkFastJSON2Class();
            available.add("Fastjson2");
        } catch (Throwable ignored) {
        }
        try {
            checkFastJSONClass();
            available.add("Fastjson");
        } catch (Throwable ignored) {
        }
        try {
            checkJacsonClass();
            available.add("Jackson");
        } catch (Throwable ignored) {
        }
        try {
            checkGsonClass();
            available.add("Gson");
        } catch (Throwable ignored) {
        }
        return available;
    }

    /**
     * 当默认自动选择生效且类路径存在多个可用 JSON 实现时，输出一次性 WARN 提示；
     * 若仅存在单个实现或此前已告警则不重复输出。
     *
     * @param activeConverter 当前实际生效的默认 JSON 转换器
     */
    public void warnIfMultipleAvailable(final ForestJsonConverter activeConverter) {
        if (activeConverter == null || MULTI_IMPL_WARNED.get()) {
            return;
        }
        final List<String> available = detectAvailableConverterNames();
        if (available.size() < 2) {
            return;
        }
        if (MULTI_IMPL_WARNED.compareAndSet(false, true)) {
            final String activeName = resolveConverterDisplayName(activeConverter);
            log.warn("[Forest] Detected multiple JSON libraries on classpath: " + available
                    + ", using default JSON converter '" + activeName
                    + "' (priority: Fastjson2 > Fastjson > Jackson > Gson). "
                    + "To specify explicitly, configure 'forest.converters.json.type', "
                    + "register a ForestJsonConverter bean, or call configuration.setJsonConverter(...).");
        }
    }

    private static String resolveConverterDisplayName(final ForestJsonConverter converter) {
        if (converter instanceof ForestFastjson2Converter) {
            return "Fastjson2 (" + converter.getClass().getSimpleName() + ")";
        }
        if (converter instanceof ForestFastjsonConverter) {
            return "Fastjson (" + converter.getClass().getSimpleName() + ")";
        }
        if (converter instanceof ForestJacksonConverter) {
            return "Jackson (" + converter.getClass().getSimpleName() + ")";
        }
        if (converter instanceof ForestGsonConverter) {
            return "Gson (" + converter.getClass().getSimpleName() + ")";
        }
        return converter.getClass().getName();
    }

    /**
     * 仅供单元测试重置多实现一次性告警去重标记
     */
    static void resetMultiImplWarnedForTest() {
        MULTI_IMPL_WARNED.set(false);
    }
}
