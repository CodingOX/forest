package com.dtflys.forest.lifecycles.file;

import com.dtflys.forest.ForestGenericClient;
import com.dtflys.forest.converter.ForestConverter;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.extensions.DownloadFile;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.interceptor.ResponseResult;
import com.dtflys.forest.lifecycles.MethodAnnotationLifeCycle;
import com.dtflys.forest.logging.ForestLogHandler;
import com.dtflys.forest.logging.LogConfiguration;
import com.dtflys.forest.reflection.ForestMethod;
import com.dtflys.forest.utils.ForestDataType;
import com.dtflys.forest.utils.ForestProgress;
import com.dtflys.forest.utils.ReflectUtils;
import com.dtflys.forest.utils.StringUtils;
import org.apache.commons.io.FileUtils;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;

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

    private Type getResultType(Type type) {
        if (type == null) {
            return Void.class;
        }
        final Class<?> clazz = ReflectUtils.toClass(type);
        if (ForestResponse.class.isAssignableFrom(clazz)) {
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

        final boolean fromRemote = StringUtils.isBlank(filename);
        if (fromRemote) {
            // 读取未清洗的原始远端文件名，确保恶意路径穿越（如 ../pwned.txt）由 resolveSafeTargetFile 严格抛错拒绝而非静默落盘
            filename = response.getRawFilename();
        }
        final LogConfiguration logConfiguration = request.getLogConfiguration();
        final ForestLogHandler logHandler = logConfiguration.getLogHandler();
        final File dir = new File(dirPath);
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
        InputStream in = null;
        try {
            in = response.getInputStream();
        } catch (Exception e) {
            throw new ForestRuntimeException(e);
        }
        final String path = file.getAbsolutePath();
        Object resultData = null;
        try {
            FileUtils.copyInputStreamToFile(in, file);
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
                resultData = converter.convertToJavaObject(file, resultType);
                response.setResult(resultData);
            }
        } catch (IOException e) {
            throw new ForestRuntimeException(e);
        } finally {
            try {
                in.close();
            } catch (IOException e) {
                throw new ForestRuntimeException(e);
            }
        }

    }


}
