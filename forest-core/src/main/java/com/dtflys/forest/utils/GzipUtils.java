package com.dtflys.forest.utils;

import com.dtflys.forest.exceptions.ForestRuntimeException;
import org.apache.commons.io.IOUtils;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * GZIP工具类
 *
 * @author gongjun[jun.gong@thebeastshop.com]
 * @since 1.5.1
 */
public class GzipUtils {

    /**
     * 判断是否为gzip（兼容 RFC 标准的 {@code gzip} 与 {@code x-gzip} 别名）
     * <p>根据Response传回的Content-Encoding来判断是否为gzip压缩的内容</p>
     *
     * @param contentEncoding 内容编码
     * @return {@code true}为gzip压缩内容, 否则不是
     */
    public static boolean isGzip(String contentEncoding) {
        if (contentEncoding != null) {
            String[] encodes = contentEncoding.split(",");
            if (encodes.length > 0) {
                for (String encode : encodes) {
                    String trimmed = encode.trim();
                    if ("gzip".equalsIgnoreCase(trimmed) || "x-gzip".equalsIgnoreCase(trimmed)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * 判断响应 {@code Content-Encoding} 是否匹配当前请求允许解压的 GZIP 编码配置
     * <p>仅支持 {@code gzip}/{@code x-gzip}（两者互为别名）；若显式指定了非 gzip 编码（如 {@code br}）则不触发 GZIP 解压</p>
     *
     * @param contentEncoding  响应头 Content-Encoding
     * @param expectedEncoding {@code @DecompressGzip(encoding = ...)} 配置值，为空时按 {@code gzip} 处理
     * @return {@code true}: 应按 GZIP 解压
     */
    public static boolean matchesGzipEncoding(String contentEncoding, String expectedEncoding) {
        if (StringUtils.isNotBlank(expectedEncoding) && !isGzip(expectedEncoding)) {
            return false;
        }
        return isGzip(contentEncoding);
    }

    /**
     * 校验字节数组是否具备 GZIP 标准 2 字节魔数（{@code 0x1f 0x8b}）
     *
     * @param bytes 字节数组
     * @return {@code true}: 具备 GZIP 魔数
     */
    public static boolean isGzipMagic(byte[] bytes) {
        return bytes != null
                && bytes.length >= 2
                && bytes[0] == (byte) 0x1f
                && bytes[1] == (byte) 0x8b;
    }

    /**
     * 将 GZIP 字节数组解压为明文字节数组
     *
     * @param bytes GZIP 压缩字节数组
     * @return 解压后的明文字节数组
     * @throws IOException 流损坏或解压失败时抛出
     */
    public static byte[] decompressGzipToByteArray(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length == 0) {
            return bytes == null ? null : new byte[0];
        }
        try (GZIPInputStream gzipIn = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
            return IOUtils.toByteArray(gzipIn);
        }
    }

    /**
     * 基于 2 字节魔数探测包装流式输入流：
     * <ul>
     *     <li>空流（0 字节）：直接返回原流且 {@code actuallyGzipOut[0] = false}，避免 204/空体误抛 {@code EOFException}；</li>
     *     <li>非 {@code 0x1f 0x8b} 魔数（如网关 502 明文错误页错带 {@code Content-Encoding: gzip}）：通过 {@link PushbackInputStream} 无损退回已读 1~2 字节并返回原流；</li>
     *     <li>确为 {@code 0x1f 0x8b} 魔数：退回魔数并包装为 {@link GZIPInputStream}，后续若流截断或 CRC 损坏将正常抛出 {@link IOException}。</li>
     * </ul>
     * <p>探测循环显式处理网络单次 {@code read()} 短读（返回 1 字节）情况，直至凑满 2 字节或遇真实 EOF。</p>
     *
     * @param rawIn           原始输入流
     * @param actuallyGzipOut 可选长度为 1 的布尔输出槽，返回最终是否按 GZIP 包装
     * @return 可直接读取的输入流
     * @throws IOException 读取或初始化 GZIP 流异常
     */
    public static InputStream wrapGzipInputStreamIfMagic(InputStream rawIn, boolean[] actuallyGzipOut) throws IOException {
        if (rawIn == null) {
            if (actuallyGzipOut != null && actuallyGzipOut.length > 0) {
                actuallyGzipOut[0] = false;
            }
            return null;
        }
        final PushbackInputStream pb = new PushbackInputStream(rawIn, 2);
        final byte[] header = new byte[2];
        int totalRead = 0;
        while (totalRead < 2) {
            final int n = pb.read(header, totalRead, 2 - totalRead);
            if (n == -1) {
                break;
            }
            totalRead += n;
        }
        if (totalRead == 0) {
            if (actuallyGzipOut != null && actuallyGzipOut.length > 0) {
                actuallyGzipOut[0] = false;
            }
            return pb;
        }
        pb.unread(header, 0, totalRead);
        if (totalRead == 2 && header[0] == (byte) 0x1f && header[1] == (byte) 0x8b) {
            if (actuallyGzipOut != null && actuallyGzipOut.length > 0) {
                actuallyGzipOut[0] = true;
            }
            return new GZIPInputStream(pb);
        }
        if (actuallyGzipOut != null && actuallyGzipOut.length > 0) {
            actuallyGzipOut[0] = false;
        }
        return pb;
    }

    /**
     * 压缩字节数组数据
     *
     * @param bytes 字节数组数据
     * @return 压缩过的字节数组
     */
    public static byte[] compressGzip(byte[] bytes) {
        ByteArrayOutputStream byteArrayOutputStream = new ByteArrayOutputStream();
        try (GZIPOutputStream outputStream = new GZIPOutputStream(byteArrayOutputStream)) {
            outputStream.write(bytes);
            outputStream.flush();
            outputStream.finish();
        } catch (Throwable th) {
            throw new ForestRuntimeException(th);
        }
        return byteArrayOutputStream.toByteArray();
    }

    /**
     * 压缩字符串数据
     *
     * @param text 字符串数据
     * @param charset 字符集
     * @return 压缩过的字节数组
     */
    public static byte[] compressGzip(String text, Charset charset) {
        return compressGzip(text.getBytes(charset));
    }

    /**
     * 压缩字符串数据
     *
     * @param text 字符串数据
     * @return 压缩过的字节数组
     */
    public static byte[] compressGzip(String text) {
        return compressGzip(text.getBytes(StandardCharsets.UTF_8));
    }


    /**
     * 将InputStream转换为GZIPInputStream
     *
     * @param in {@link InputStream}实例
     * @return {@link GZIPInputStream}实例
     * @throws IOException IO异常
     */
    public static GZIPInputStream decompressGzipInputStream(InputStream in) throws IOException {
        GZIPInputStream gzipInputStream = new GZIPInputStream(in);
        return gzipInputStream;
    }

    /**
     * 将GZIP输入流解压为字节数组
     *
     * @param gzipIn {@link GZIPInputStream}实例
     * @return 字节数组
     * @throws IOException IO异常
     */
    public static byte[] decompressGzipToByteArray(GZIPInputStream gzipIn) throws IOException {
        return IOUtils.toByteArray(gzipIn);
    }

    /**
     * 将GZIP输入流解压为字符串
     *
     * @param gzipIn {@link GZIPInputStream}实例
     * @param encoding 字符串编码
     * @return 字符串
     * @throws IOException IO异常
     */
    public static String decompressGzipToString(GZIPInputStream gzipIn, String encoding) throws IOException {
        return IOUtils.toString(gzipIn, encoding);
    }

    /**
     * 将GZIP输入流解压为字节数组
     *
     * @param in {@link InputStream}实例
     * @return 字节数组
     * @throws IOException IO异常
     */
    public static byte[] decompressGzipToByteArray(InputStream in) throws IOException {
        return IOUtils.toByteArray(decompressGzipInputStream(in));
    }

    /**
     * 将GZIP输入流解压为字符串
     *
     * @param in {@link InputStream}实例
     * @param encoding 字符串编码
     * @return 字符串
     * @throws IOException IO异常
     */
    public static String decompressGzipToString(InputStream in, String encoding) throws IOException {
        return IOUtils.toString(decompressGzipInputStream(in), encoding);
    }

    /**
     * 将GZIP输入流解压为字符串
     *
     * @param bytes 字节数组
     * @param encoding 字符串编码
     * @return 字符串
     * @throws IOException IO异常
     */
    public static String decompressGzipToString(byte[] bytes, String encoding) throws IOException {
        return IOUtils.toString(decompressGzipInputStream(new ByteArrayInputStream(bytes)), encoding);
    }


}
