package com.dtflys.forest.test.convert.xml.jakartaxml;

import com.dtflys.forest.Forest;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.converter.ConvertOptions;
import com.dtflys.forest.converter.xml.jakartaxml.ForestJakartaXmlConverter;
import com.dtflys.forest.http.ForestBody;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.body.ByteArrayRequestBody;
import com.dtflys.forest.http.body.StringRequestBody;
import com.dtflys.forest.reflection.ConstantVariable;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.Rule;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #32：验证 ForestJakartaXmlConverter 在 application/xml 下直通 gzip byte[] / InputStream 而不丢弃请求体。
 */
public class TestIssue32JakartaXmlBinaryBody {

    @Rule
    public MockWebServer server = new MockWebServer();

    private static byte[] gzip(String text) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (GZIPOutputStream gos = new GZIPOutputStream(baos)) {
            gos.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return baos.toByteArray();
    }

    @Test
    public void testJakartaXmlConverterPreservesGzipBinaryAndInputStreamBody() throws Exception {
        byte[] gzipBytes = gzip("<root><msg>hello-jakarta</msg></root>");

        for (String backend : Arrays.asList("okhttp3", "httpclient")) {
            ForestConfiguration config = ForestConfiguration.createConfiguration();
            config.setBackendName(backend);
            config.setXmlConverter(new ForestJakartaXmlConverter());

            server.enqueue(new MockResponse().setBody("ok-bytes"));
            String r1 = config.post("http://127.0.0.1:" + server.getPort() + "/xml-gzip")
                    .addHeader("Content-Type", "application/xml")
                    .addHeader("Content-Encoding", "gzip")
                    .addBody(gzipBytes)
                    .executeAsString();
            assertThat(r1).isEqualTo("ok-bytes");
            RecordedRequest rec1 = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(rec1.getBody().readByteArray()).containsExactly(gzipBytes);

            server.enqueue(new MockResponse().setBody("ok-stream"));
            String r2 = config.post("http://127.0.0.1:" + server.getPort() + "/xml-gzip-stream")
                    .addHeader("Content-Type", "application/xml")
                    .addHeader("Content-Encoding", "gzip")
                    .addBody(new ByteArrayInputStream(gzipBytes))
                    .executeAsString();
            assertThat(r2).isEqualTo("ok-stream");
            RecordedRequest rec2 = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(rec2.getBody().readByteArray()).containsExactly(gzipBytes);
        }
    }

    @Test
    public void testJakartaXmlConverterMixedBodyAndNullCharsetSafety() throws Exception {
        ForestJakartaXmlConverter converter = new ForestJakartaXmlConverter();
        byte[] gzipBytes = gzip("<item/>");

        ForestRequest<?> req = Forest.post("http://127.0.0.1/xml-mixed");
        ForestBody mixed = new ForestBody(req);
        mixed.add(new StringRequestBody(new ConstantVariable("<hdr/>")));
        mixed.add(new ByteArrayRequestBody(gzipBytes));
        byte[] encoded = converter.encodeRequestBody(mixed, null, ConvertOptions.defaultOptions());
        byte[] prefix = "<hdr/>".getBytes(StandardCharsets.UTF_8);
        byte[] expected = new byte[prefix.length + gzipBytes.length];
        System.arraycopy(prefix, 0, expected, 0, prefix.length);
        System.arraycopy(gzipBytes, 0, expected, prefix.length, gzipBytes.length);
        assertThat(encoded).containsExactly(expected);

        ForestBody pureText = new ForestBody(req);
        pureText.add(new StringRequestBody(new ConstantVariable("<a/>")));
        pureText.add(new StringRequestBody(new ConstantVariable("<b/>")));
        byte[] utf16 = converter.encodeRequestBody(pureText, StandardCharsets.UTF_16, ConvertOptions.defaultOptions());
        assertThat(utf16).containsExactly("<a/><b/>".getBytes(StandardCharsets.UTF_16));
    }
}
