package com.dtflys.forest.handler;

import com.dtflys.forest.backend.ContentType;
import com.dtflys.forest.converter.ForestConverter;
import com.dtflys.forest.exceptions.ForestHandlerException;
import com.dtflys.forest.result.ByteArrayResultHandler;
import com.dtflys.forest.result.FutureResultHandler;
import com.dtflys.forest.result.InputStreamResultHandler;
import com.dtflys.forest.result.ResponseResultHandler;
import com.dtflys.forest.result.ResultTypeHandler;
import com.dtflys.forest.result.ResultTypeHandlerManager;
import com.dtflys.forest.result.SSEResultHandler;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.http.Res;
import com.dtflys.forest.lifecycles.file.DownloadLifeCycle;
import com.dtflys.forest.reflection.MethodLifeCycleHandler;
import com.dtflys.forest.utils.ForestDataType;
import com.dtflys.forest.utils.ReflectUtils;

import java.io.File;
import java.io.InputStream;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

/**
 * @author gongjun[jun.gong@thebeastshop.com]
 * @since 2016-05-04
 */
public class ResultHandler {

    protected boolean isReceivedResponseData(Res response) {
        if (response == null) {
            return false;
        }
        return response.isReceivedResponseData();
    }

    /**
     * 进行转换并获取结果
     *
     * @param request Forest 请求对象
     * @param response Forest 响应对象
     * @param resultType {@link Type} 实例
     * @return 转换后的对象
     * @since 1.5.27
     */
    public Object getResult(ForestRequest request, Res response, Type resultType) {
        final Type resolvedType = ReflectUtils.toType(resultType);
        final Class<?> clazz = ReflectUtils.toClass(resolvedType);
        return getResult(null, request, response, resolvedType, clazz);
    }

    public Object getResult(Optional<?> resultOpt, ForestRequest request, Res response, Type resultType) {
        final Type resolvedType = ReflectUtils.toType(resultType);
        final Class<?> clazz = ReflectUtils.toClass(resolvedType);
        return getResult(resultOpt, request, response, resolvedType, clazz);
    }


    /**
     * 进行转换并获取结果
     *
     * @param request Forest 请求对象
     * @param response Forest 响应对象
     * @param resultClass {@link Class} 实例
     * @return 转换后的对象
     * @since 1.5.27
     */
    public Object getResult(ForestRequest request, Res response, Class resultClass) {
        final Type type = ReflectUtils.toType(resultClass);
        return getResult(null, request, response, type, resultClass);
    }

    public Object getResult(Optional<?> resultOpt, ForestRequest request, Res response, Class resultClass) {
        final Type type = ReflectUtils.toType(resultClass);
        return getResult(resultOpt, request, response, type, resultClass);
    }



    private ForestHandlerException markAndWrapConversionFailure(Throwable cause, ForestRequest request, Res response) {
        final ForestHandlerException wrapped = cause instanceof ForestHandlerException
                ? (ForestHandlerException) cause
                : new ForestHandlerException(cause, request, (ForestResponse) response);
        if (response instanceof ForestResponse) {
            ((ForestResponse<?>) response).markResultConversionFailed(wrapped);
        }
        return wrapped;
    }

    public Object getResult(Optional<?> resultOpt, ForestRequest request, Res response, Type resultType, Class resultClass) {
        // 统一解包 TypeReference，保证五参核心入口直接被调用时同样保留真实泛型
        final Type resolvedType = ReflectUtils.toType(resultType);
        final Class<?> resolvedClass = resultClass != null ? resultClass : ReflectUtils.toClass(resolvedType);
        String optStringValue = null;
        if (resultOpt != null) {
            if (Optional.class.isAssignableFrom(resolvedClass)) {
                return resultOpt;
            }
            final Object optValue = resultOpt.orElse(null);
            if (optValue == null) {
                return null;
            }
            final Class<?> optValueClass = optValue.getClass();
            if (ReflectUtils.isAssignableFrom(resolvedClass, optValueClass)) {
                return optValue;
            }
            if (Res.class.isAssignableFrom(resolvedClass)) {
                final ParameterizedType parameterizedType = ReflectUtils.toParameterizedType(resolvedType);
                if (parameterizedType == null) {
                    response.setResult(optValue);
                    return response;
                }
                final Type[] argTypes = parameterizedType.getActualTypeArguments();
                if (argTypes.length == 0) {
                    response.setResult(optValue);
                    return response;
                }
                final Type argType = argTypes[0];
                final Class argClass = ReflectUtils.toClass(argType);
                if (argClass.isAssignableFrom(optValueClass)) {
                    response.setResult(optValue);
                    return response;
                }
            }
            if (ReflectUtils.isPrimaryType(optValueClass)) {
                optStringValue = String.valueOf(optValue);
            }
        }
        if (request.isDownloadFile()) {
            return null;
        }
        if (isReceivedResponseData(response)) {
            try {
                if (void.class.isAssignableFrom(resolvedClass) || Void.class.isAssignableFrom(resolvedClass)) {
                    return null;
                }
                // 处理特殊类型
                final ResultTypeHandlerManager resultTypeHandlerManager = request.getConfiguration().getResultTypeHandlerManager();
                final ResultTypeHandler resultTypeHandler = resultTypeHandlerManager.matchHandler(resolvedClass, resolvedType);
                if (resultTypeHandler != null) {
                    return resultTypeHandler.getResult(resultOpt, request, response, resolvedType, resolvedClass, this);
                }
                
                final Object attFile = request.getAttachment(DownloadLifeCycle.ATTACHMENT_NAME_FILE);
                if (attFile != null && attFile instanceof File) {
                    final ForestConverter converter = request.getConfiguration().getConverter(ForestDataType.JSON);
                    try {
                        return converter.convertToJavaObject(attFile, resolvedType);
                    } catch (Exception convEx) {
                        throw markAndWrapConversionFailure(convEx, request, response);
                    }
                }
                String responseText = null;
                if (CharSequence.class.isAssignableFrom(resolvedClass)) {
                    try {
                        responseText = optStringValue != null ? optStringValue : response.readAsString();
                    } catch (Throwable th) {
                        request.getLifeCycleHandler().handleError(request, (ForestResponse) response, th);
                    }
                }
                else {
                    try {
                        responseText = optStringValue != null ? optStringValue : null;
                    } catch (Throwable th) {
                        request.getLifeCycleHandler().handleError(request, (ForestResponse) response, th);
                    }
                }
                final ContentType contentType = response.getContentType();
                final ForestConverter decoder = request.getDecoder();

                if (responseText != null && CharSequence.class.isAssignableFrom(resolvedClass)) {
                    return responseText;
                }

                final ForestDataType dataType = request.getDataType();
                final ForestConverter converter = decoder != null ? decoder : request.getConfiguration().getConverter(dataType);
                if (responseText != null && contentType != null && contentType.canReadAsString()) {
                    try {
                        return converter.convertToJavaObject(responseText, resolvedType);
                    } catch (Exception convEx) {
                        throw markAndWrapConversionFailure(convEx, request, response);
                    }
                }
                Charset charset = null; 
                String resCharset = response.getCharset();
                if (resCharset != null) {
                    charset = Charset.forName(resCharset);
                }
                if (optStringValue != null) {
                    try {
                        return converter.convertToJavaObject(optStringValue.getBytes(StandardCharsets.UTF_8), resolvedType, charset);
                    } catch (Exception convEx) {
                        throw markAndWrapConversionFailure(convEx, request, response);
                    }
                }

                // 严格保障流关闭与响应关闭的异常不会覆盖主转换异常，且不发生自抑制
                Throwable primary = null;
                Throwable streamCloseEx = null;
                InputStream inputStream = null;
                try {
                    inputStream = response.getInputStream();
                    try {
                        return converter.convertToJavaObject(inputStream, resolvedType, charset);
                    } catch (Exception convEx) {
                        primary = markAndWrapConversionFailure(convEx, request, response);
                        throw (ForestHandlerException) primary;
                    } catch (Throwable th) {
                        primary = th;
                        throw th;
                    }
                } catch (Throwable th) {
                    if (primary == null) {
                        primary = th;
                    }
                    throw th;
                } finally {
                    if (inputStream != null) {
                        try {
                            inputStream.close();
                        } catch (Throwable closeEx) {
                            if (primary != null) {
                                MethodLifeCycleHandler.addSuppressedSafe(primary, closeEx);
                            } else {
                                streamCloseEx = closeEx;
                            }
                        }
                    }
                    try {
                        response.close();
                    } catch (Throwable closeEx) {
                        if (primary != null) {
                            MethodLifeCycleHandler.addSuppressedSafe(primary, closeEx);
                        } else if (streamCloseEx != null) {
                            MethodLifeCycleHandler.addSuppressedSafe(streamCloseEx, closeEx);
                        } else {
                            throw closeEx;
                        }
                    }
                    if (primary == null && streamCloseEx != null) {
                        if (streamCloseEx instanceof RuntimeException) {
                            throw (RuntimeException) streamCloseEx;
                        }
                        if (streamCloseEx instanceof Error) {
                            throw (Error) streamCloseEx;
                        }
                        throw new ForestHandlerException(streamCloseEx, request, (ForestResponse) response);
                    }
                }
            } catch (ForestHandlerException e) {
                throw e;
            } catch (Exception e) {
                throw new ForestHandlerException(e, request, (ForestResponse) response);
            }
        }
        else if (Res.class.isAssignableFrom(resolvedClass)) {
            return response;
        }
        return null;
    }

}
