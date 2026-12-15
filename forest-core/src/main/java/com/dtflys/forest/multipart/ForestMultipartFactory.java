package com.dtflys.forest.multipart;

import com.dtflys.forest.config.VariableScope;
import com.dtflys.forest.exceptions.ForestNoFileNameException;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.mapping.MappingTemplate;
import com.dtflys.forest.mapping.SubVariableScope;
import com.dtflys.forest.reflection.ForestMethod;
import com.dtflys.forest.utils.StringUtils;

import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Array;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class ForestMultipartFactory<T> {

    private final ForestMethod<?> method;

    /**
     * 写时复制快照映射：保留注册顺序，读路径无锁且并发注册安全
     */
    private static volatile Map<Class<?>, Class<?>> multipartTypeMap = Collections.emptyMap();

    private final Class<T> paramType;

    private final String partContentType;

    protected ForestMultipartFactory(ForestMethod<?> method, Class<T> paramType,
                                     String partContentType, int index,
                                     MappingTemplate nameTemplate,
                                     MappingTemplate fileNameTemplate) {
        this.method = method;
        this.paramType = paramType;
        this.partContentType = partContentType;
        this.index = index;
        this.nameTemplate = nameTemplate;
        this.fileNameTemplate = fileNameTemplate;
    }

    public static synchronized <P, M> void registerFactory(Class<P> paramType, Class<M> multipartType) {
        Map<Class<?>, Class<?>> next = new LinkedHashMap<>(multipartTypeMap);
        next.put(paramType, multipartType);
        multipartTypeMap = Collections.unmodifiableMap(next);
    }

    /**
     * 解析参数类型对应的 {@link ForestMultipart} 实现类：
     * 优先精确命中，未命中时按 {@code isAssignableFrom} 回退并优先选最具体（子类型最窄）的已注册键。
     */
    private static Class<?> resolveMultipartType(final Class<?> pType) {
        if (pType == null) {
            return null;
        }
        final Map<Class<?>, Class<?>> snapshot = multipartTypeMap;
        final Class<?> exact = snapshot.get(pType);
        if (exact != null) {
            return exact;
        }
        Class<?> bestKey = null;
        Class<?> bestMultipartType = null;
        for (final Map.Entry<Class<?>, Class<?>> entry : snapshot.entrySet()) {
            final Class<?> registeredKey = entry.getKey();
            if (registeredKey.isAssignableFrom(pType)) {
                if (bestKey == null || (bestKey.isAssignableFrom(registeredKey) && !registeredKey.equals(bestKey))) {
                    bestKey = registeredKey;
                    bestMultipartType = entry.getValue();
                }
            }
        }
        return bestMultipartType;
    }


    public static <P> ForestMultipartFactory<P> createFactory(
            ForestMethod<?> method,
            Class<P> paramType,
            int index,
            MappingTemplate nameTemplate,
            MappingTemplate fileNameTemplate,
            String partContentType) {
        if (multipartTypeMap.containsKey(paramType) ||
            Map.class.isAssignableFrom(paramType) ||
            Iterable.class.isAssignableFrom(paramType) ||
            paramType.isArray() ||
            ForestMultipart.class.isAssignableFrom(paramType) ||
            resolveMultipartType(paramType) != null) {
            return new ForestMultipartFactory<>(method, paramType, partContentType, index, nameTemplate, fileNameTemplate);
        }
        throw new ForestRuntimeException("[Forest] Can not wrap parameter type \"" + paramType.getName() + "\" in ForestMultipart");
    }

    static {
        registerFactory(File.class, FileMultipart.class);
        registerFactory(String.class, FilePathMultipart.class);
        registerFactory(InputStream.class, InputStreamMultipart.class);
        registerFactory(byte[].class, ByteArrayMultipart.class);
    }

    private final int index;

    private final MappingTemplate nameTemplate;

    private final MappingTemplate fileNameTemplate;


    public int getIndex() {
        return index;
    }

    public MappingTemplate getNameTemplate() {
        return nameTemplate.clone();
    }

    public MappingTemplate getFileNameTemplate() {
        return fileNameTemplate.clone();
    }

    public <M extends ForestMultipart<T, ?>> M create(String name, String fileName, T data, String contentType) {
        return create(paramType, name, fileName, data, contentType);
    }

    @SuppressWarnings("unchecked")
    public <M extends ForestMultipart<T, ?>> M create(Class<T> pType, String name, String fileName, T data, String contentType) {
        if (data instanceof ForestMultipart) {
            ForestMultipart multipart = (ForestMultipart) data;
            if (StringUtils.isEmpty(multipart.getName()) && StringUtils.isNotEmpty(name)) {
                multipart.setName(name);
            }
            // ByteArrayMultipart / InputStreamMultipart 未设 fileName 时调 getOriginalFileName() 会抛 ForestNoFileNameException，需安全探测
            String originalFileName = null;
            try {
                originalFileName = multipart.getOriginalFileName();
            } catch (ForestNoFileNameException ignored) {
            }
            if (StringUtils.isEmpty(originalFileName) && StringUtils.isNotEmpty(fileName)) {
                // 修复原笔误：应填入 fileName 而非表单字段名 name
                multipart.setFileName(fileName);
            }
            return (M) multipart;
        }
        if (pType == null) {
            pType = paramType;
        }
        Class<M> multipartType = (Class<M>) resolveMultipartType(pType);
        if (multipartType == null && data != null) {
            multipartType = (Class<M>) resolveMultipartType(data.getClass());
        }
        if (multipartType == null) {
            final String typeName = pType != null ? pType.getName() : (data != null ? data.getClass().getName() : "null");
            throw new ForestRuntimeException("[Forest] Can not wrap parameter type \"" + typeName + "\" in ForestMultipart");
        }
        try {
            M multipart = multipartType.newInstance();
            multipart.setName(name);
            multipart.setFileName(fileName);
            multipart.setData(data);
            multipart.setContentType(contentType);
            return multipart;
        } catch (InstantiationException e) {
            throw new ForestRuntimeException(e);
        } catch (IllegalAccessException e) {
            throw new ForestRuntimeException(e);
        }
    }

    @SuppressWarnings("unchecked")
    public void addMultipart(ForestRequest request, MappingTemplate nameTemplate, MappingTemplate fileNameTemplate, Object data, List<ForestMultipart> multiparts, Object[] args) {
        if (data == null) {
            return;
        }
        String contentType = partContentType;
        VariableScope parentScope = request;
        if (data instanceof Iterable) {
            Iterable dataCollection = (Iterable) data;
            Iterator iterator = dataCollection.iterator();
            if (!iterator.hasNext()) {
                return;
            }
            int i = 0;
            for (Object item : dataCollection) {
                int currentIndex = i++;
                if (item == null) {
                    continue;
                }
                SubVariableScope scope = new SubVariableScope(parentScope);
                scope.setVariable("_it", item);
                scope.setVariable("_index", currentIndex);
                String name = nameTemplate.render(scope, args);
                String fileName = fileNameTemplate.render(scope, args);
                ForestMultipart multipart = create((Class<T>) item.getClass(), name, fileName, (T) item, contentType);
                multiparts.add(multipart);
            }
        } else if (data.getClass().isArray()) {
            int len = Array.getLength(data);
            if (len == 0) {
                return;
            }
            // 直接基于数组类型区分 byte[] / Byte[] 与普通对象数组，避免首元素为 null 时 Array.get(data, 0) NPE
            if (data instanceof byte[]) {
                SubVariableScope scope = new SubVariableScope(parentScope);
                scope.setVariable("_it", data);
                String name = nameTemplate.render(scope, args);
                String fileName = fileNameTemplate.render(scope, args);
                ForestMultipart multipart = create((Class<T>) byte[].class, name, fileName, (T) data, contentType);
                multiparts.add(multipart);
                return;
            }
            if (data instanceof Byte[]) {
                Byte[] boxed = (Byte[]) data;
                byte[] unboxed = new byte[boxed.length];
                for (int k = 0; k < boxed.length; k++) {
                    if (boxed[k] == null) {
                        throw new ForestRuntimeException("[Forest] Byte[] multipart data cannot contain null element at index " + k);
                    }
                    unboxed[k] = boxed[k];
                }
                SubVariableScope scope = new SubVariableScope(parentScope);
                scope.setVariable("_it", unboxed);
                String name = nameTemplate.render(scope, args);
                String fileName = fileNameTemplate.render(scope, args);
                ForestMultipart multipart = create((Class<T>) byte[].class, name, fileName, (T) unboxed, contentType);
                multiparts.add(multipart);
                return;
            }
            for (int j = 0; j < len; j++) {
                Object item = Array.get(data, j);
                if (item == null) {
                    continue;
                }
                SubVariableScope scope = new SubVariableScope(parentScope);
                scope.setVariable("_it", item);
                scope.setVariable("_index", j);
                String name = nameTemplate.render(scope, args);
                String fileName = fileNameTemplate.render(scope, args);
                ForestMultipart multipart = create((Class<T>) item.getClass(), name, fileName, (T) item, contentType);
                multiparts.add(multipart);
            }
        } else if (data instanceof Map) {
            Map map = (Map) data;
            int i = 0;
            for (Object key : map.keySet()) {
                int currentIndex = i++;
                Object item = map.get(key);
                if (item == null) {
                    continue;
                }
                SubVariableScope scope = new SubVariableScope(parentScope);
                scope.setVariable("_it", item);
                scope.setVariable("_key", key);
                scope.setVariable("_index", currentIndex);
                String itemName = nameTemplate.render(scope, args);
                String fileName = fileNameTemplate.render(scope, args);
                ForestMultipart multipart = create((Class<T>) item.getClass(), itemName, fileName, (T) item, contentType);
                multiparts.add(multipart);
            }
        } else {
            SubVariableScope scope = new SubVariableScope(parentScope);
            scope.setVariable("_it", data);
            String name = nameTemplate.render(scope, args);
            String fileName = fileNameTemplate.render(scope, args);
            ForestMultipart multipart = create(name, fileName, (T) data, contentType);
            multiparts.add(multipart);
        }
    }

}
