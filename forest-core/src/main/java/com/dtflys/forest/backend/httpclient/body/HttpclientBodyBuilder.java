package com.dtflys.forest.backend.httpclient.body;

import com.dtflys.forest.backend.body.AbstractBodyBuilder;
import com.dtflys.forest.converter.json.ForestJsonConverter;
import com.dtflys.forest.handler.LifeCycleHandler;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestRequestBody;
import com.dtflys.forest.http.body.NameValueRequestBody;
import com.dtflys.forest.http.body.ObjectRequestBody;
import com.dtflys.forest.mapping.MappingTemplate;
import com.dtflys.forest.multipart.ForestMultipart;
import com.dtflys.forest.utils.StringUtils;
import org.apache.http.HttpEntity;
import org.apache.http.client.methods.HttpEntityEnclosingRequestBase;
import org.apache.http.entity.ByteArrayEntity;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.StringEntity;
import org.apache.http.entity.mime.FormBodyPart;
import org.apache.http.entity.mime.FormBodyPartBuilder;
import org.apache.http.entity.mime.HttpMultipartMode;
import org.apache.http.entity.mime.MIME;
import org.apache.http.entity.mime.MultipartEntityBuilder;
import org.apache.http.entity.mime.content.AbstractContentBody;

import java.net.URLConnection;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * HttpClient后端的请求Body构造器
 *
 * @author gongjun[jun.gong@thebeastshop.com]
 * @since 2017-05-19 14:52
 */
public class HttpclientBodyBuilder<T extends HttpEntityEnclosingRequestBase> extends AbstractBodyBuilder<T> {


    @Override
    protected void setStringBody(
            T httpReq,
            ForestRequest request,
            String text,
            String charset,
            com.dtflys.forest.backend.ContentType mineContentType,
            String contentType,
            boolean mergeCharset) {
        // 空 charset 显式兜底 UTF-8，避免 StringEntity(text, null) 回落 ISO-8859-1 乱码
        final Charset effectiveCharset = StringUtils.isNotBlank(charset)
                ? Charset.forName(charset)
                : (mineContentType != null && mineContentType.getCharset() != null ? mineContentType.getCharset() : StandardCharsets.UTF_8);
        final String effectiveContentType = resolveEffectiveContentType(
                request, contentType, mineContentType, charset, mergeCharset, null);
        StringEntity entity = new StringEntity(text, effectiveCharset);
        if (StringUtils.isNotBlank(effectiveContentType)) {
            entity.setContentType(effectiveContentType);
        }
        httpReq.setEntity(entity);
    }

    private void addMultipart(MultipartEntityBuilder entityBuilder,
                              String name, Object value, String contentType,
                              Charset charset, ForestJsonConverter jsonConverter) {
        if (value == null) {
            return;
        }
        if (StringUtils.isEmpty(contentType)) {
            contentType = "text/plain";
        }
        String text =  MappingTemplate.getParameterValue(jsonConverter, value);
        ContentType itemContentType = ContentType.create(contentType, charset);
        entityBuilder.addTextBody(name, text, itemContentType);
    }


    @Override
    protected void setFileBody(T httpReq,
                               ForestRequest request,
                               Charset charset,
                               String contentType,
                               LifeCycleHandler lifeCycleHandler) {
        // 统一通过 ensureMultipartBoundary 生成并回写 boundary，兼容 bodyType=MULTIPART 无显式头及含 charset 参数场景
        String boundary = ensureMultipartBoundary(request, contentType);
        MultipartEntityBuilder entityBuilder = MultipartEntityBuilder.create();
        entityBuilder.setBoundary(boundary);
        final String rawContentType = request.getContentType();
        if (StringUtils.isNotBlank(rawContentType)) {
            final com.dtflys.forest.backend.ContentType parsed =
                    new com.dtflys.forest.backend.ContentType(rawContentType, StandardCharsets.UTF_8);
            if (parsed.isMultipart() && StringUtils.isNotBlank(parsed.getSubType())) {
                // 同步 multipart 子类型（如 multipart/mixed），与 OkHttp3 保持对称
                entityBuilder.setMimeSubtype(parsed.getSubType());
            }
        }
        // 统一使用 UTF-8（或请求指定字符集）+ RFC6532 模式，修复仅上传单文件时回退 STRICT/US-ASCII 导致中文文件名变 ???? 乱码的问题
        ForestJsonConverter jsonConverter = request.getConfiguration().getJsonConverter();
        Charset effectiveCharset = charset != null ? charset : StandardCharsets.UTF_8;
        entityBuilder.setCharset(effectiveCharset);
        entityBuilder.setMode(HttpMultipartMode.RFC6532);
        for (ForestRequestBody item : request.body()) {
            if (item instanceof NameValueRequestBody) {
                NameValueRequestBody nameValueItem = (NameValueRequestBody) item;
                String name = nameValueItem.getName();
                Object value = nameValueItem.getValue();
                String partContentType = nameValueItem.getContentType();
                addMultipart(entityBuilder, name, value, partContentType, effectiveCharset, jsonConverter);

            } else if (item instanceof ObjectRequestBody) {
                Object obj = ((ObjectRequestBody) item).getObject();
                if (obj == null) {
                    continue;
                }
                Map<String, Object> attrs = jsonConverter.convertObjectToMap(obj, request);
                for (Map.Entry<String, Object> entry : attrs.entrySet()) {
                    String name = entry.getKey();
                    Object value = entry.getValue();
                    addMultipart(entityBuilder, name, value, null, effectiveCharset, jsonConverter);
                }
            }
        }
        List<ForestMultipart> multiparts = request.getMultiparts();
        if (!multiparts.isEmpty() && lifeCycleHandler != null && !request.isDownloadFile()) {
            request.setUploadProgressEnabled(true);
        }
        for (ForestMultipart multipart : multiparts) {
            String name = multipart.getName();
            String fileName = multipart.getOriginalFileName();
            String partContentType = multipart.getContentType();

            ContentType ctype = null;

            if (StringUtils.isNotEmpty(partContentType)) {
                ctype = ContentType.create(partContentType, effectiveCharset);
            }
            if (ctype == null) {
                String mimeType = URLConnection.guessContentTypeFromName(fileName);
                if (mimeType == null) {
                    // guess this is a video uploading
                    ctype = ContentType.create(com.dtflys.forest.backend.ContentType.MULTIPART_FORM_DATA, effectiveCharset);
                } else {
                    ctype = ContentType.create(mimeType);
                }
            }
            AbstractContentBody contentBody = null;
            if (multipart.isFile()) {
                contentBody = new HttpclientMultipartFileBody(request, multipart.getFile(), ctype, fileName, lifeCycleHandler);
            } else {
                contentBody = new HttpclientMultipartCommonBody(request, multipart, ctype, fileName, lifeCycleHandler);
            }
            // 使用 FormBodyPartBuilder 显式写入带 RFC 5987 filename*=UTF-8'' 的 Content-Disposition
            String disposition = buildMultipartContentDisposition(name, fileName);
            FormBodyPart part = FormBodyPartBuilder.create(name, contentBody)
                    .setField(MIME.CONTENT_DISPOSITION, disposition)
                    .build();
            entityBuilder.addPart(part);
        }
        HttpEntity entity = entityBuilder.build();
        httpReq.setEntity(entity);
    }


    @Override
    protected void setBinaryBody(T httpReq,
                                 ForestRequest request,
                                 String charset,
                                 String contentTypeWithoutParams,
                                 final com.dtflys.forest.backend.ContentType mineContentType,
                                 byte[] bytes,
                                 boolean mergeCharset) {
        setBinaryBody(httpReq, request, charset, contentTypeWithoutParams, mineContentType, bytes, mergeCharset, null);
    }

    @Override
    protected void setBinaryBody(T httpReq,
                                 ForestRequest request,
                                 String charset,
                                 String contentTypeWithoutParams,
                                 final com.dtflys.forest.backend.ContentType mineContentType,
                                 byte[] bytes,
                                 boolean mergeCharset,
                                 LifeCycleHandler lifeCycleHandler) {
        final String effectiveContentType = resolveEffectiveContentType(
                request,
                contentTypeWithoutParams,
                mineContentType,
                charset,
                mergeCharset,
                ContentType.APPLICATION_OCTET_STREAM.toString());
        final ByteArrayEntity entity;
        if (shouldReportUploadProgress(request, lifeCycleHandler)) {
            request.setUploadProgressEnabled(true);
            entity = new HttpclientProgressByteArrayEntity(request, bytes, lifeCycleHandler);
        } else {
            entity = new ByteArrayEntity(bytes);
        }
        // 使用 entity.setContentType(String) 完整保留 domain-name 等自定义参数，避免 ContentType.create 对分号参数抛 IllegalArgumentException
        if (StringUtils.isNotBlank(effectiveContentType)) {
            entity.setContentType(effectiveContentType);
        }
        httpReq.setEntity(entity);
    }


}
