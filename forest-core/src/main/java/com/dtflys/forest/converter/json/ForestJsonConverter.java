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

import com.dtflys.forest.converter.ConvertOptions;
import com.dtflys.forest.converter.ForestConverter;
import com.dtflys.forest.converter.ForestEncoder;
import com.dtflys.forest.http.ForestBody;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestRequestBody;
import com.dtflys.forest.http.Lazy;
import com.dtflys.forest.http.body.BinaryRequestBody;
import com.dtflys.forest.http.body.ByteArrayRequestBody;
import com.dtflys.forest.http.body.NameValueRequestBody;
import com.dtflys.forest.http.body.ObjectRequestBody;
import com.dtflys.forest.http.body.StringRequestBody;
import com.dtflys.forest.reflection.ForestVariable;
import com.dtflys.forest.utils.ForestDataType;

import java.lang.reflect.Array;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.Collection;
import java.util.List;
import java.util.Map;


/**
 * Forest的JSON数据转换接口
 *
 * @author gongjun
 * @since 2016-05-30
 */
public interface ForestJsonConverter extends ForestConverter<String>, ForestEncoder {


    /**
     * 将源对象转换为Map对象
     *
     * @param obj 源对象
     * @param request 请求对象
     * @param options 转换选项
     * @return 转换后的Map对象
     * @since 1.5.29
     */
    Map<String, Object> convertObjectToMap(Object obj, ForestRequest request, ConvertOptions options);

    /**
     * 将源对象转换为Map对象
     *
     * @param obj  源对象
     * @param request 请求对象
     * @return 转换后的Map对象
     */
    default Map<String, Object> convertObjectToMap(final Object obj, final ForestRequest request) {
        return convertObjectToMap(obj, request, ConvertOptions.defaultOptions());
    }


    default Map<String, Object> convertObjectToMap(final Object obj) {
        return convertObjectToMap(obj, null, ConvertOptions.defaultOptions());
    }


    /**
     * 设置日期格式
     * @param format 日期格式化模板字符
     */
    void setDateFormat(String format);

    /**
     * 获取日期格式
     * @return 日期格式化模板字符
     */
    String getDateFormat();

    /**
     * 校验给定文本是否符合严格 JSON 语法。
     * <p>默认返回 {@code true} 由各 JSON 反序列化器自身把关；对于默认宽松解析的实现（如 Gson），
     * 可重写此方法在 {@code Object.class} 自动转换场景下拒绝非标准 JSON 文本（如 {@code "[INFO]"}），
     * 同时避免在 {@code DefaultAutoConverter} 中直接静态引用可选依赖类。
     *
     * @param source 待校验文本
     * @return {@code true} 表示符合严格 JSON 语法
     */
    default boolean isStrictValidJson(String source) {
        return true;
    }

    @Override
    default byte[] encodeRequestBody(final ForestBody body, final Charset charset, final ConvertOptions options) {
        final Charset cs = charset != null ? charset : StandardCharsets.UTF_8;
        final List<ForestRequestBody> bodyList = new LinkedList<>(body);
        final ForestRequest request = body.getRequest();
        if (!bodyList.isEmpty()) {
            Object toJsonObj = bodyList;
            Map<String, Object> jsonMap = null;
            List<Object> jsonArray = null;
            if (bodyList.size() == 1) {
                final ForestRequestBody single = bodyList.get(0);
                if (single instanceof StringRequestBody) {
                    // 按请求的显式字符集（如 Content-Type 中声明的 GBK）编码文本请求体，避免 StringRequestBody.getByteArray() 回退 JVM 默认编码
                    final String contentStr = ((StringRequestBody) single).getContent();
                    return contentStr == null ? new byte[0] : contentStr.getBytes(cs);
                }
                if (single instanceof BinaryRequestBody
                        || (single != null && single.getDefaultBodyType() == ForestDataType.BINARY)) {
                    final byte[] bytes = single.getByteArray();
                    return bytes != null ? bytes : new byte[0];
                }
            }
            for (final ForestRequestBody bodyItem : bodyList) {
                if (bodyItem instanceof NameValueRequestBody) {
                    if (jsonMap == null) {
                        jsonMap = new LinkedHashMap<>(bodyList.size());
                    }
                    final NameValueRequestBody nameValueItem = (NameValueRequestBody) bodyItem;
                    final String name = nameValueItem.getName();
                    if (options != null && options.shouldExclude(name)) {
                        continue;
                    }
                    if (!nameValueItem.canGetValue()) {
                        continue;
                    }
                    Object value = nameValueItem.getOriginalValue();
                    if (options != null) {
                        value = options.getValue(value, request);
                        if (options.shouldIgnore(value)) {
                            continue;
                        }
                    } else if (value instanceof ForestVariable) {
                        // options 为空时亦须解包 ConstantVariable / ForestVariable，防止把包装对象序列化进 JSON
                        value = ForestVariable.getValue((ForestVariable) value, request);
                    }
                    jsonMap.put(name, value);
                } else if (bodyItem instanceof StringRequestBody) {
                    final String content = bodyItem.toString();
                    final Map<String, Object> subMap = this.convertObjectToMap(content, request);
                    if (subMap != null) {
                        if (jsonMap == null) {
                            jsonMap = new LinkedHashMap<>(bodyList.size());
                        }
                        jsonMap.putAll(subMap);
                    } else {
                        jsonArray = jsonArray != null ? jsonArray : new LinkedList<>();
                        jsonArray.add(content);
                    }
                } else if (bodyItem instanceof ObjectRequestBody) {
                    final Object obj = ((ObjectRequestBody) bodyItem).getObject();
                    if (obj == null) {
                        continue;
                    }
                    final Class<?> cls = obj.getClass();
                    if (obj instanceof Collection) {
                        jsonArray = jsonArray != null ? jsonArray : new LinkedList<>();
                        jsonArray.addAll((Collection<?>) obj);
                    } else if (!(obj instanceof byte[]) && cls.isArray()) {
                        jsonArray = jsonArray != null ? jsonArray : new LinkedList<>();
                        final int len = Array.getLength(obj);
                        for (int i = 0; i < len; i++) {
                            Object item = Array.get(obj, i);
                            jsonArray.add(item);
                        }
                    } else {
                        final Map<String, Object> subMap = this.convertObjectToMap(obj, request, options);
                        if (subMap == null) {
                            continue;
                        }
                        if (jsonMap == null) {
                            jsonMap = new LinkedHashMap<>(bodyList.size());
                        }
                        jsonMap.putAll(subMap);
                    }
                }
            }
            if (jsonMap != null) {
                toJsonObj = jsonMap;
            } else if (jsonArray != null) {
                toJsonObj = jsonArray;
            }
            String text = null;
            if (toJsonObj instanceof CharSequence || toJsonObj instanceof StringRequestBody) {
                text = toJsonObj.toString();
                return text.getBytes(cs);
            } else if (toJsonObj instanceof ObjectRequestBody) {
                text = this.encodeToString(((ObjectRequestBody) toJsonObj).getObject());
                return text.getBytes(cs);
            } else if (toJsonObj instanceof NameValueRequestBody) {
                final Map<String, Object> subMap = new HashMap<>(1);
                subMap.put(((NameValueRequestBody) toJsonObj).getName(), ((NameValueRequestBody) toJsonObj).getValue());
                text = this.encodeToString(subMap);
                return text.getBytes(cs);
            } else if (toJsonObj instanceof ByteArrayRequestBody) {
                final byte[] bytes = ((ByteArrayRequestBody) toJsonObj).getByteArray();
                return bytes;
            } else {
                text = this.encodeToString(toJsonObj);
                return text.getBytes(cs);
            }
        }
        return new byte[0];
    }
}
