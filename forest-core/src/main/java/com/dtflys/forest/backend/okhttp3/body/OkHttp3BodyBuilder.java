package com.dtflys.forest.backend.okhttp3.body;

import com.dtflys.forest.backend.ContentType;
import com.dtflys.forest.backend.body.AbstractBodyBuilder;
import com.dtflys.forest.converter.json.ForestJsonConverter;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.handler.LifeCycleHandler;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestRequestBody;
import com.dtflys.forest.http.body.NameValueRequestBody;
import com.dtflys.forest.http.body.ObjectRequestBody;
import com.dtflys.forest.mapping.MappingTemplate;
import com.dtflys.forest.multipart.ByteArrayMultipart;
import com.dtflys.forest.multipart.ForestMultipart;
import com.dtflys.forest.utils.ReflectUtils;
import com.dtflys.forest.utils.RequestNameValue;
import com.dtflys.forest.utils.StringUtils;
import com.google.protobuf.ByteString;
import okhttp3.*;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.net.URLConnection;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;

/**
 * @author gongjun[jun.gong@thebeastshop.com]
 * @since 2018-02-27 18:18
 */
public class OkHttp3BodyBuilder extends AbstractBodyBuilder<Request.Builder> {

    /**
     * 安全解析 MediaType（OkHttp 4 Kotlin 实现对 MediaType.parse 强制非空参数，null 需提前兜底）
     */
    private static MediaType parseMediaType(String contentType) {
        return StringUtils.isNotBlank(contentType) ? MediaType.parse(contentType) : null;
    }

    @Override
    protected void setStringBody(Request.Builder builder, ForestRequest request, String text, String charset, ContentType mineContentType, String contentType, boolean mergeCharset) {
        final String effectiveContentType = resolveEffectiveContentType(
                request, contentType, mineContentType, charset, mergeCharset, null);
        MediaType mediaType = null;
        if (StringUtils.isNotBlank(effectiveContentType)) {
            mediaType = parseMediaType(effectiveContentType);
            if (mediaType == null) {
                throw new ForestRuntimeException("[Forest] '" + effectiveContentType + "' is not a valid content type");
            }
        }
        final Charset cs = StringUtils.isNotBlank(charset)
                ? Charset.forName(charset)
                : (mineContentType != null && mineContentType.getCharset() != null ? mineContentType.getCharset() : StandardCharsets.UTF_8);
        final byte[] bytes = text.getBytes(cs);
        final RequestBody body = RequestBody.create(bytes, mediaType);
        builder.method(request.getType().getName(), body);
    }

    private boolean addMultipart(MultipartBody.Builder bodyBuilder,
                                 String name, Object value, String contentType,
                                 Charset charset, ForestJsonConverter jsonConverter) {
        if (value == null) {
            return false;
        }
        if (StringUtils.isEmpty(contentType)) {
            contentType = "text/plain";
        }
        final MediaType partMediaType = parseMediaType(contentType);
        if (partMediaType == null) {
            throw new ForestRuntimeException("[Forest] '" + contentType + "' is not a valid content type");
        }
        final String paramValue = MappingTemplate.getParameterValue(jsonConverter, value);
        final RequestBody requestBody = new OkHttpTextPartBody(paramValue != null ? paramValue : "", partMediaType);
        final MultipartBody.Part part = MultipartBody.Part.createFormData(name, null, requestBody);
        bodyBuilder.addPart(part);
        return true;
    }


    @Override
    protected void setFileBody(Request.Builder builder,
                               ForestRequest request,
                               Charset charset, String contentType,
                               LifeCycleHandler lifeCycleHandler) {
        String boundary = ensureMultipartBoundary(request, contentType);
        // 剥离已有 boundary 参数但完整保留 multipart 子类型与其他自定义参数（如 charset / custom-param）
        final String typeWithoutBoundary = stripBoundaryParameter(request.getContentType());
        MediaType multipartType = parseMediaType(typeWithoutBoundary);
        if (multipartType == null || !"multipart".equalsIgnoreCase(multipartType.type())) {
            // 显式指定 multipart/form-data，避免回落至 OkHttp 默认 multipart/mixed
            multipartType = MultipartBody.FORM;
        }
        // OkHttp 4 内部以未加引号形式拼接 "$type; boundary=$boundary"，若用户传入含 '=' 等非 token 字符则重生成安全 token 并回写请求头
        if (parseMediaType(multipartType.toString() + "; boundary=" + boundary) == null) {
            boundary = StringUtils.generateBoundary();
            request.setBoundary(boundary);
        }
        final MultipartBody.Builder bodyBuilder = new MultipartBody.Builder(boundary);
        bodyBuilder.setType(multipartType);
        final ForestJsonConverter jsonConverter = request.getConfiguration().getJsonConverter();
        final List<ForestMultipart> multiparts = request.getMultiparts();
        int partsCount = 0;
        for (ForestRequestBody item : request.body()) {
            if (item instanceof NameValueRequestBody) {
                final NameValueRequestBody nameValueItem = (NameValueRequestBody) item;
                final String name = nameValueItem.getName();
                final Object value = nameValueItem.getValue();
                final String partContentType = nameValueItem.getContentType();
                if (addMultipart(bodyBuilder, name, value, partContentType, charset, jsonConverter)) {
                    partsCount++;
                }
            } else if (item instanceof ObjectRequestBody) {
                final Object obj = ((ObjectRequestBody) item).getObject();
                if (obj == null) {
                    continue;
                }
                final Map<String, Object> attrs = jsonConverter.convertObjectToMap(obj, request);
                for (Map.Entry<String, Object> entry : attrs.entrySet()) {
                    final String name = entry.getKey();
                    final Object value = entry.getValue();
                    if (addMultipart(bodyBuilder, name, value, null, charset, jsonConverter)) {
                        partsCount++;
                    }
                }
            }
        }
        boolean hasOneShotPart = false;
        if (!multiparts.isEmpty() && lifeCycleHandler != null && !request.isDownloadFile()) {
            request.setUploadProgressEnabled(true);
        }
        for (ForestMultipart multipart : multiparts) {
            partsCount++;
            final RequestBody fileBody = createFileBody(request, multipart, charset, lifeCycleHandler);
            if (fileBody.isOneShot()) {
                hasOneShotPart = true;
            }
            final String disposition = buildMultipartContentDisposition(multipart.getName(), multipart.getOriginalFileName());
            // 使用 addUnsafeNonAscii 允许在 filename="..." 中保留 UTF-8 字符，同时携带 RFC 5987 filename*=UTF-8''
            final Headers partHeaders = new Headers.Builder()
                    .addUnsafeNonAscii("Content-Disposition", disposition)
                    .build();
            bodyBuilder.addPart(MultipartBody.Part.create(partHeaders, fileBody));
        }
        // 没有任何 parts 的时候
        // 绕过 okhttp 的空 multipart 错误
        if (partsCount == 0) {
            addMultipart(bodyBuilder, "", "", "text/plain", charset, jsonConverter);
        }
        final MultipartBody body = bodyBuilder.build();
        final RequestBody finalBody = hasOneShotPart ? new OkHttpOneShotMultipartBody(body) : body;
        builder.method(request.getType().getName(), finalBody);
    }

    private RequestBody createFileBody(ForestRequest request, ForestMultipart multipart, Charset charset, LifeCycleHandler lifeCycleHandler) {
        RequestBody wrappedBody, requestBody;
        final String partContentType = multipart.getContentType();
        MediaType fileMediaType = null;
        if (StringUtils.isNotEmpty(partContentType)) {
            fileMediaType = parseMediaType(partContentType);
        }

        if (fileMediaType == null) {
            final String mimeType = URLConnection.guessContentTypeFromName(multipart.getOriginalFileName());
            if (mimeType == null) {
                // guess this is a video uploading
                fileMediaType = parseMediaType(com.dtflys.forest.backend.ContentType.MULTIPART_FORM_DATA);
            } else {
                fileMediaType = parseMediaType(mimeType);
            }
        }

        if (multipart.isFile()) {
            requestBody = RequestBody.create(multipart.getFile(), fileMediaType);
        } else if (multipart instanceof ByteArrayMultipart) {
            // 内存字节数组型 Multipart 可安全重复读取，直接构造可重放 RequestBody
            requestBody = RequestBody.create(multipart.getBytes(), fileMediaType);
        } else {
            // 非 File / ByteArray 类型的 Multipart（如 InputStream / MultipartFile）走 8KB 流式上传，防止大文件 OOM 并记录一次性消费语义
            requestBody = new OkHttpStreamingBody(
                    fileMediaType,
                    multipart.getInputStream(),
                    multipart.getSize(),
                    request,
                    multipart.isRepeatable());
        }

        wrappedBody = new OkHttpMultipartBody(request, requestBody, lifeCycleHandler);
        return wrappedBody;
    }

    @Override
    protected void setBinaryBody(
            final Request.Builder builder,
            final ForestRequest request,
            final String charset,
            final String contentTypeWithoutParams,
            final ContentType mineContentType,
            final byte[] bytes,
            boolean mergeCharset) {
        setBinaryBody(builder, request, charset, contentTypeWithoutParams, mineContentType, bytes, mergeCharset, null);
    }

    @Override
    protected void setBinaryBody(
            final Request.Builder builder,
            final ForestRequest request,
            final String charset,
            final String contentTypeWithoutParams,
            final ContentType mineContentType,
            final byte[] bytes,
            final boolean mergeCharset,
            final LifeCycleHandler lifeCycleHandler) {
        final String effectiveContentType = resolveEffectiveContentType(
                request,
                contentTypeWithoutParams,
                mineContentType,
                charset,
                mergeCharset,
                ContentType.APPLICATION_OCTET_STREAM);
        final MediaType mediaType = parseMediaType(effectiveContentType);
        if (mediaType == null) {
            throw new ForestRuntimeException("[Forest] '" + effectiveContentType + "' is not a valid content type");
        }
        final RequestBody body;
        if (shouldReportUploadProgress(request, lifeCycleHandler)) {
            request.setUploadProgressEnabled(true);
            body = new OkHttpProgressBinaryBody(request, bytes, mediaType, lifeCycleHandler);
        } else {
            body = RequestBody.create(bytes, mediaType);
        }
        builder.method(request.getType().getName(), body);
    }
}
