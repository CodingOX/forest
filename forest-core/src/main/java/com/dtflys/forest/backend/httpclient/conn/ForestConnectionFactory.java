package com.dtflys.forest.backend.httpclient.conn;

import com.dtflys.forest.http.ForestProxy;
import com.dtflys.forest.http.ForestProxyType;
import com.dtflys.forest.http.ForestRequest;
import org.apache.http.HttpHost;
import org.apache.http.conn.socket.PlainConnectionSocketFactory;
import org.apache.http.protocol.HttpContext;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;

public class ForestConnectionFactory extends PlainConnectionSocketFactory {

    @Override
    public Socket createSocket(HttpContext context) throws IOException {
        final ForestRequest<?> currentRequest = HttpContextUtils.getCurrentRequest(context);
        final ForestProxy proxy = currentRequest.getProxy();
        if (proxy != null && proxy.getType() == ForestProxyType.SOCKS) {
            return new Socket(new Proxy(Proxy.Type.SOCKS, new InetSocketAddress(proxy.getHost(), proxy.getPort())));
        }
        return super.createSocket(context);
    }

    @Override
    public Socket connectSocket(int connectTimeout, Socket socket, HttpHost host, InetSocketAddress remoteAddress, InetSocketAddress localAddress, HttpContext context) throws IOException {
        final ForestRequest<?> currentRequest = HttpContextUtils.getCurrentRequest(context);
        final Socket sock = socket != null ? socket : createSocket(context);
        // 在 DefaultHttpClientConnectionOperator 覆写之后为建连/代理 CONNECT 握手阶段设置请求级 SO_TIMEOUT，避免永久挂起
        applyHandshakeSoTimeout(sock, currentRequest);
        final ForestProxy proxy = currentRequest != null ? currentRequest.getProxy() : null;
        final InetSocketAddress address = proxy != null && proxy.getType() == ForestProxyType.SOCKS
                ? InetSocketAddress.createUnresolved(host.getHostName(), host.getPort())
                : remoteAddress;
        return super.connectSocket(connectTimeout, sock, host, address, localAddress, context);
    }

    /**
     * 为 HttpClient 建连、代理 {@code CONNECT} 及 TLS 握手阶段设置单次阻塞读取超时 {@code SO_TIMEOUT}：
     * 优先使用请求有效 {@code readTimeout}（取 SSE 放大前的原始配置，与 OkHttp 4 对齐）；
     * 当 {@code readTimeout == 0}（无限读）时回落有效 {@code connectTimeout} 防止握手挂死。
     */
    static void applyHandshakeSoTimeout(final Socket socket, final ForestRequest<?> currentRequest) throws IOException {
        if (socket == null || currentRequest == null) {
            return;
        }
        final int connectTimeout = currentRequest.resolveConnectTimeout();
        final int readTimeout = currentRequest.resolveReadTimeout();
        final int handshakeTimeout = readTimeout > 0 ? readTimeout : Math.max(connectTimeout, 0);
        socket.setSoTimeout(handshakeTimeout);
    }
}
