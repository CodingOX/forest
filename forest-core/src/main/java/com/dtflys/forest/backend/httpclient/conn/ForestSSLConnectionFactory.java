package com.dtflys.forest.backend.httpclient.conn;

import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestProxy;
import com.dtflys.forest.http.ForestProxyType;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.ssl.SSLKeyStore;
import org.apache.http.HttpHost;
import org.apache.http.conn.socket.LayeredConnectionSocketFactory;
import org.apache.http.conn.ssl.SSLConnectionSocketFactory;
import org.apache.http.protocol.HttpContext;

import javax.net.SocketFactory;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;


public class ForestSSLConnectionFactory implements LayeredConnectionSocketFactory {


    public ForestSSLConnectionFactory() {
    }

    @Override
    public Socket createSocket(HttpContext context) throws IOException {
        final ForestRequest<?> currentRequest = HttpContextUtils.getCurrentRequest(context);
        final ForestProxy proxy = currentRequest.getProxy();
        if (proxy != null && proxy.getType() == ForestProxyType.SOCKS) {
            return new Socket(new Proxy(Proxy.Type.SOCKS, new InetSocketAddress(proxy.getHost(), proxy.getPort())));
        }
        return SocketFactory.getDefault().createSocket();
    }

    @Override
    public Socket connectSocket(final int connectTimeout, final Socket socket, final HttpHost host, final InetSocketAddress remoteAddress, final InetSocketAddress localAddress, final HttpContext context) throws IOException {
        final ForestRequest<?> currentRequest = HttpContextUtils.getCurrentRequest(context);
        final Socket sock = socket != null ? socket : createSocket(context);
        // 在 TCP 建连与 TLS 握手前按当前请求设置 SO_TIMEOUT，杜绝 TLS 握手对端无响应时无限阻塞
        ForestConnectionFactory.applyHandshakeSoTimeout(sock, currentRequest);
        final ForestProxy proxy = currentRequest != null ? currentRequest.getProxy() : null;
        final InetSocketAddress address = proxy != null && proxy.getType() == ForestProxyType.SOCKS
                ? InetSocketAddress.createUnresolved(host.getHostName(), host.getPort())
                : remoteAddress;
        final Socket connectSocket = getSslConnectionSocketFactory(currentRequest).connectSocket(connectTimeout, sock, host, address, localAddress, context);
        return connectSocket;
    }


    @Override
    public Socket createLayeredSocket(Socket socket, String target, int port, HttpContext context) throws IOException {
        ForestRequest currentRequest = HttpContextUtils.getCurrentRequest(context);
        // 通过 HTTP 代理建立隧道后进行 TLS 握手前同样应用请求级握手 SO_TIMEOUT
        ForestConnectionFactory.applyHandshakeSoTimeout(socket, currentRequest);
        Socket connectSocket = getSslConnectionSocketFactory(currentRequest).createLayeredSocket(socket, target, port, context);
        return connectSocket;
    }

    private String[][] getSupportedSSLProtocolsAndCipherSuites(ForestRequest request) {
        SSLSocketFactory sslFactory = request.getSSLSocketFactory();
        try (SSLSocket socket = (SSLSocket) sslFactory.createSocket()) {
            String[] protocols = socket.getSupportedProtocols();
            String[] cipherSuites = socket.getSupportedCipherSuites();
            return new String[][]{protocols, cipherSuites};
        } catch (IOException e) {
            throw new ForestRuntimeException(e);
        }
    }

    /**
     * 根据当前请求构建独立的SSLConnectionSocketFactory
     *
     * @param request 当前请求
     * @return
     */
    private SSLConnectionSocketFactory getSslConnectionSocketFactory(ForestRequest request) {
        SSLSocketFactory sslSocketFactory = request.getSSLSocketFactory();
        SSLKeyStore keyStore = request.getKeyStore();
        String[][] protocolsAndCipherSuites = getSupportedSSLProtocolsAndCipherSuites(request);
        SSLConnectionSocketFactory factory =
                new SSLConnectionSocketFactory(
                        sslSocketFactory,
                        keyStore == null ? protocolsAndCipherSuites[0] : keyStore.getProtocols(),
                        keyStore == null ? protocolsAndCipherSuites[1] : keyStore.getCipherSuites(),
                        request.hostnameVerifier());
        return factory;
    }



}
