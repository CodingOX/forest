package com.dtflys.forest.lifecycles.file;

import com.dtflys.forest.ForestGenericClient;
import com.dtflys.forest.converter.ForestConverter;
import com.dtflys.forest.exceptions.ForestHandlerException;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.extensions.DownloadFile;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.http.Res;
import com.dtflys.forest.http.UnclosedResponse;
import com.dtflys.forest.interceptor.ResponseResult;
import com.dtflys.forest.lifecycles.MethodAnnotationLifeCycle;
import com.dtflys.forest.logging.ForestLogHandler;
import com.dtflys.forest.logging.LogConfiguration;
import com.dtflys.forest.reflection.ForestMethod;
import com.dtflys.forest.reflection.MethodLifeCycleHandler;
import com.dtflys.forest.utils.ForestDataType;
import com.dtflys.forest.utils.ForestProgress;
import com.dtflys.forest.utils.ReflectUtils;
import com.dtflys.forest.utils.StringUtils;
import org.apache.commons.io.FileUtils;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * 文件下载生命周期
 * @author gongjun[dt_flys@hotmail.com]
 * @since 2020-08-04 02:29
 */
public class DownloadLifeCycle implements MethodAnnotationLifeCycle<DownloadFile, Void> {

    public final static String ATTACHMENT_NAME_FILE = "__file";


    @Override
    public void onMethodInitialized(ForestMethod method, DownloadFile annotation) {
    }


    @Override
    public void onInvokeMethod(ForestRequest request, ForestMethod method, Object[] args) {
        final Type resultType = method.getResultType();
        addAttribute(request, "__resultType", resultType);
        request.setDownloadFile(true);
    }


    @Override
    public boolean beforeExecute(ForestRequest request) {
        final ForestMethod<?> forestMethod = request.getMethod();
        if (forestMethod == null) {
            final Type resultType = getResultType(request.getLifeCycleHandler().getResultType());
            addAttribute(request, "__resultType", resultType);
            request.setDownloadFile(true);
        }
        return true;
    }

    /**
     * 判断框架是否拥有该下载请求的原始 HTTP 响应关闭责任
     * <p>注意：{@code @DownloadFile} 返回 {@link InputStream} 时返回的是对已落盘文件新开的独立文件流，原始 HTTP 响应仍必须由框架关闭；
     * 仅声明返回 {@link UnclosedResponse} 且正常交付时才将响应关闭责任转移给调用方。</p>
     */
    public static boolean shouldCloseDownloadResponse(final ForestRequest request, final Class<?> declaredReturnRawClass) {
        return request != null
                && request.isDownloadFile()
                && (declaredReturnRawClass == null || !UnclosedResponse.class.isAssignableFrom(declaredReturnRawClass));
    }

    private Type getResultType(Type type) {
        if (type == null) {
            return Void.class;
        }
        final Class<?> clazz = ReflectUtils.toClass(type);
        if (Res.class.isAssignableFrom(clazz)) {
            if (type instanceof ParameterizedType) {
                final Type[] types = ((ParameterizedType) type).getActualTypeArguments();
                if (types.length > 0) {
                    return types[0];
                }
            }
        }
        return type;
    }

    @Override
    public void onProgress(ForestProgress progress) {
    }

    /**
     * 校验并解析安全的下载目标文件，防止通过远端 Content-Disposition 或恶意文件名触发路径穿越（CWE-22）
     *
     * @param dir        下载目标目录
     * @param filename   目标文件名
     * @param fromRemote 是否来源于远端响应头或 URL 推导
     * @return 校验通过的目标文件对象
     */
    public static File resolveSafeTargetFile(final File dir, final String filename, final boolean fromRemote) {
        if (StringUtils.isBlank(filename) || filename.indexOf('\0') >= 0) {
            throw new ForestRuntimeException("Illegal download filename: '" + filename + "'");
        }
        final String trimmed = filename.trim();
        if (".".equals(trimmed) || "..".equals(trimmed)) {
            throw new ForestRuntimeException("Illegal download filename: '" + filename + "'");
        }
        // 来源于远端响应头的文件名不允许包含任何路径分隔符，防止绝对路径或子目录逃逸
        if (fromRemote && (trimmed.contains("/") || trimmed.contains("\\"))) {
            throw new ForestRuntimeException("Illegal remote download filename containing path separator: '" + filename + "'");
        }
        final Path baseDir = dir.toPath().toAbsolutePath().normalize();
        final Path targetPath;
        try {
            targetPath = baseDir.resolve(trimmed).normalize();
        } catch (InvalidPathException e) {
            throw new ForestRuntimeException("Illegal download filename: '" + filename + "'", e);
        }
        // 强校验规范化后的最终路径必须严格位于下载目录内部
        if (!targetPath.startsWith(baseDir) || targetPath.equals(baseDir)) {
            throw new ForestRuntimeException("Download path escapes target directory: '" + filename + "'");
        }
        return targetPath.toFile();
    }

    @Override
    public void onSuccess(Void data, ForestRequest request, ForestResponse response) {
        final String dirPath = getAttributeAsString(request, "dir");
        String filename = getAttributeAsString(request, "filename");
        final Type resultType = getAttribute(request, "__resultType", Type.class);
        final Class<?> declaredReturnRawClass = request.getLifeCycleHandler() != null
                ? ReflectUtils.toClass(request.getLifeCycleHandler().getResultType())
                : null;
        final boolean shouldCloseOnSuccess = shouldCloseDownloadResponse(request, declaredReturnRawClass);

        final boolean fromRemote = StringUtils.isBlank(filename);
        if (fromRemote) {
            // 读取未清洗的原始远端文件名，确保恶意路径穿越（如 ../pwned.txt）由 resolveSafeTargetFile 严格抛错拒绝而非静默落盘
            filename = response.getRawFilename();
        }
        final LogConfiguration logConfiguration = request.getLogConfiguration();
        final ForestLogHandler logHandler = logConfiguration.getLogHandler();
        final File dir = new File(dirPath);
        Throwable primaryException = null;
        InputStream in = null;
        Path tempPath = null;
        try {
            final File file;
            try {
                file = resolveSafeTargetFile(dir, filename, fromRemote);
            } catch (ForestRuntimeException ex) {
                response.setException(ex);
                throw ex;
            }
            if (!dir.exists()) {
                try {
                    dir.mkdirs();
                    if (logConfiguration.isLogEnabled()) {
                        logHandler.logContent("Created directory '" + dirPath + "' successful.");
                    }
                } catch (Throwable th) {
                    throw new ForestRuntimeException(th);
                }
            }
            try {
                in = response.getInputStream();
            } catch (Exception e) {
                throw new ForestRuntimeException(e);
            }
            final String path = file.getAbsolutePath();
            Object resultData = null;
            try {
                // 先流式写入同目录临时文件并在校验完整长度后替换目标路径，防止中途断流污染或截断已有正式文件
                tempPath = Files.createTempFile(dir.toPath(), ".forest-download-", ".tmp");
                // 使用 Files.copy（不自动关闭入参流），以便异常路径先中止底层响应再关流，避免排空未消费大文件
                final long copied = Files.copy(in, tempPath, StandardCopyOption.REPLACE_EXISTING);
                final long expectedLength = response.getContentLength();
                if (expectedLength >= 0 && copied != expectedLength) {
                    throw new EOFException("Incomplete download: expected " + expectedLength + " bytes, but got " + copied + " bytes");
                }
                in.close();
                in = null;
                try {
                    Files.move(tempPath, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException ignored) {
                    Files.move(tempPath, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
                // 文件已完整校验并提交至正式目标路径；此后若结果对象转换失败仍保留完整文件
                tempPath = null;
                FileUtils.waitFor(file, 10);
                if (logConfiguration.isLogEnabled() || !file.exists()) {
                    logHandler.logContent("Saved file '" + path + "' successful.");
                }
                request.addAttachment(ATTACHMENT_NAME_FILE, file);
                if (resultType != null) {
                    final ForestConverter converter = request
                            .getConfiguration()
                            .getConverterMap()
                            .get(ForestDataType.AUTO);
                    try {
                        resultData = converter.convertToJavaObject(file, resultType);
                    } catch (Throwable convEx) {
                        final ForestHandlerException wrapped = convEx instanceof ForestHandlerException
                                ? (ForestHandlerException) convEx
                                : new ForestHandlerException(convEx, request, response);
                        response.markResultConversionFailed(wrapped);
                        throw wrapped;
                    }
                    response.setResult(resultData);
                }
            } catch (IOException e) {
                throw new ForestRuntimeException(e);
            }
        } catch (Throwable th) {
            primaryException = th;
            throw th;
        } finally {
            if (tempPath != null) {
                try {
                    Files.deleteIfExists(tempPath);
                } catch (Throwable delEx) {
                    MethodLifeCycleHandler.addSuppressedSafe(primaryException, delEx);
                }
            }
            if (primaryException != null) {
                // 失败/早退路径先快速中止底层 HTTP 响应，再清理输入流，杜绝排空剩余流与覆盖主异常
                try {
                    response.abortAndClose();
                } catch (Throwable closeEx) {
                    MethodLifeCycleHandler.addSuppressedSafe(primaryException, closeEx);
                }
                if (in != null) {
                    try {
                        in.close();
                    } catch (Throwable closeEx) {
                        MethodLifeCycleHandler.addSuppressedSafe(primaryException, closeEx);
                    }
                }
            } else {
                Throwable closeErr = null;
                if (in != null) {
                    try {
                        in.close();
                    } catch (Throwable closeEx) {
                        closeErr = closeEx;
                    }
                }
                if (shouldCloseOnSuccess) {
                    try {
                        response.close();
                    } catch (Throwable closeEx) {
                        if (closeErr != null) {
                            MethodLifeCycleHandler.addSuppressedSafe(closeErr, closeEx);
                        } else {
                            closeErr = closeEx;
                        }
                    }
                }
                if (closeErr != null) {
                    if (closeErr instanceof RuntimeException) {
                        throw (RuntimeException) closeErr;
                    }
                    if (closeErr instanceof Error) {
                        throw (Error) closeErr;
                    }
                    throw new ForestRuntimeException(closeErr);
                }
            }
        }

    }


}
