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
        final String rawContentType = request.getContentType();
        // 修复原条件误写为 isBlank 导致已声明 charset 的原始 Content-Type 无法直出
        if (StringUtils.isNotBlank(rawContentType) && mineContentType.isHasDefinedCharset()) {
            final Charset reqCharset = mineContentType.getCharset();
            final byte[] bytes = text.getBytes(reqCharset);
            final MediaType mediaType = parseMediaType(rawContentType);
            if (mediaType == null) {
                throw new ForestRuntimeException("[Forest] '" + rawContentType + "' is not a valid content type");
            }
            final RequestBody body = RequestBody.create(bytes, mediaType);
            builder.method(request.getType().getName(), body);
            return;
        }
        MediaType mediaType = parseMediaType(contentType);
        final Charset cs = charset != null ? Charset.forName(charset) : StandardCharsets.UTF_8;
        if (contentType != null) {
            if (mediaType == null) {
                throw new ForestRuntimeException("[Forest] '" + contentType + "' is not a valid content type");
            }
            final Charset mtcs = mediaType.charset();
            if (mtcs == null) {
                if (charset != null && mergeCharset) {
                    mediaType = parseMediaType(contentType + ";charset=" + charset);
                }
            }
        }
        final byte[] bytes = text.getBytes(cs);
        final RequestBody body = RequestBody.create(bytes, mediaType);
        builder.method(request.getType().getName(), body);
    }

    private void addMultipart(MultipartBody.Builder bodyBuilder,
                              String name, Object value, String contentType,
                              Charset charset, ForestJsonConverter jsonConverter) {
        if (value == null) {
            return;
        }
        if (StringUtils.isEmpty(contentType)) {
            contentType = "text/plain";
        }
        final MediaType partMediaType = parseMediaType(contentType);
        if (partMediaType == null) {
            throw new ForestRuntimeException("[Forest] '" + contentType + "' is not a valid content type");
        }
        if (partMediaType.charset() == null) {
            partMediaType.charset(charset);
        }
        final String paramValue = MappingTemplate.getParameterValue(jsonConverter, value);
        final RequestBody requestBody = RequestBody.create(paramValue != null ? paramValue : "", partMediaType);
        final MultipartBody.Part part = MultipartBody.Part.createFormData(name, null, requestBody);
        bodyBuilder.addPart(part);
    }


    @Override
    protected void setFileBody(Request.Builder builder,
                               ForestRequest request,
                               Charset charset, String contentType,
                               LifeCycleHandler lifeCycleHandler) {
        final String boundary = request.getBoundary();
        final MultipartBody.Builder bodyBuilder = StringUtils.isNotEmpty(boundary) ?
                new MultipartBody.Builder(boundary) : new MultipartBody.Builder();
        final ContentType objContentType = new ContentType(contentType, request.mineCharset());
        final MediaType mediaType = parseMediaType(objContentType.toStringWithoutParameters());
        if (mediaType != null && "multipart".equals(mediaType.type())) {
            bodyBuilder.setType(mediaType);
        }
        final ForestJsonConverter jsonConverter = request.getConfiguration().getJsonConverter();
        final List<ForestMultipart> multiparts = request.getMultiparts();
        int partsCount = 0;
        for (ForestRequestBody item : request.body()) {
            if (item instanceof NameValueRequestBody) {
                final NameValueRequestBody nameValueItem = (NameValueRequestBody) item;
                final String name = nameValueItem.getName();
                final Object value = nameValueItem.getValue();
                final String partContentType = nameValueItem.getContentType();
                partsCount++;
                addMultipart(bodyBuilder, name, value, partContentType, charset, jsonConverter);
            } else if (item instanceof ObjectRequestBody) {
                final Object obj = ((ObjectRequestBody) item).getObject();
                if (obj == null) {
                    continue;
                }
                final Map<String, Object> attrs = jsonConverter.convertObjectToMap(obj, request);
                for (Map.Entry<String, Object> entry : attrs.entrySet()) {
                    final String name = entry.getKey();
                    final Object value = entry.getValue();
                    partsCount++;
                    addMultipart(bodyBuilder, name, value, null, charset, jsonConverter);
                }
            }
        }
        for (ForestMultipart multipart : multiparts) {
            partsCount++;
            final RequestBody fileBody = createFileBody(request, multipart, charset, lifeCycleHandler);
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
        builder.method(request.getType().getName(), body);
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

        if (fileMediaType != null && fileMediaType.charset() == null) {
            fileMediaType.charset(charset);
        }
        if (multipart.isFile()) {
            requestBody = RequestBody.create(multipart.getFile(), fileMediaType);
        } else {
            // 非 File 类型的 Multipart（如 InputStream / MultipartFile）改走 8KB 流式上传，防止大文件 OOM
            requestBody = new OkHttpStreamingBody(fileMediaType, multipart.getInputStream(), multipart.getSize());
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
        final String rawContentType = request.getContentType();
        if (StringUtils.isNotBlank(rawContentType) && mineContentType.isHasDefinedCharset()) {
            final MediaType mediaType = parseMediaType(rawContentType);
            if (mediaType == null) {
                throw new ForestRuntimeException("[Forest] '" + rawContentType + "' is not a valid content type");
            }
            final RequestBody body = RequestBody.create(bytes, mediaType);
            builder.method(request.getType().getName(), body);
        } else {
            final String ctype = StringUtils.isEmpty(contentTypeWithoutParams) ? ContentType.APPLICATION_OCTET_STREAM : contentTypeWithoutParams;
            MediaType mediaType = parseMediaType(ctype);
            if (mediaType == null) {
                throw new ForestRuntimeException("[Forest] '" + ctype + "' is not a valid content type");
            }
            final Charset mtcs = mediaType.charset();
            if (mtcs == null && charset != null && mergeCharset) {
                final String newCType = ctype + ";charset=" + charset;
                mediaType = parseMediaType(newCType);
                if (mediaType == null) {
                    throw new ForestRuntimeException("[Forest] '" + newCType + "' is not a valid content type");
                }
            }
            final RequestBody body = RequestBody.create(bytes, mediaType);
            builder.method(request.getType().getName(), body);
        }
    }
}
