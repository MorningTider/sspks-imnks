package com.morningtider.spk.build.component;

import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import javax.net.ssl.SSLSocketFactory;

/**
 * 对管理员动态登记的公网镜像复核实际连接地址。使用 JVM 的默认 TLS 和主机名验证。
 */
final class PublicMirrorSockets extends SSLSocketFactory {

    static final PublicMirrorSockets INSTANCE = new PublicMirrorSockets();
    private final SSLSocketFactory delegate =
        (SSLSocketFactory) SSLSocketFactory.getDefault();

    static void requirePublic(InetAddress address) {
        byte[] ip = address.getAddress();
        int a = Byte.toUnsignedInt(ip[0]);
        int b = Byte.toUnsignedInt(ip[1]);
        if (address.isAnyLocalAddress() ||
            address.isLoopbackAddress() ||
            address.isLinkLocalAddress() ||
            address.isSiteLocalAddress() ||
            address.isMulticastAddress() ||
            (ip.length == 4 &&
                (a == 0 ||
                    a >= 224 ||
                    (a == 100 && b >= 64 && b < 128) ||
                    (a == 198 && (b == 18 || b == 19)) ||
                    (a == 192 && b == 0 && ip[2] == 0))) ||
            (ip.length == 16 &&
                ((a & 224) != 32 ||
                    (a == 32 && b == 2) ||
                    (a == 32 && b == 1 && ip[2] == 0 && ip[3] == 0)))) {
            throw new BuildException(BuildErrorCode.BUILD_MIRROR_ADDRESS);
        }
    }

    @Override
    public String[] getDefaultCipherSuites() {
        return delegate.getDefaultCipherSuites();
    }

    @Override
    public String[] getSupportedCipherSuites() {
        return delegate.getSupportedCipherSuites();
    }

    @Override
    public Socket createSocket(Socket socket,
        String host,
        int port,
        boolean close) throws IOException {
        try {
            requirePublic(socket.getInetAddress());
        } catch (BuildException error) {
            socket.close();
            throw error;
        }
        return delegate.createSocket(socket, host, port, close);
    }

    @Override
    public Socket createSocket(String host, int port) throws IOException {
        return createSocket(new Socket(host, port), host, port, true);
    }

    @Override
    public Socket createSocket(String host,
        int port,
        InetAddress local,
        int localPort) throws IOException {
        return createSocket(new Socket(host, port, local, localPort),
            host,
            port,
            true);
    }

    @Override
    public Socket createSocket(InetAddress remote,
        int port) throws IOException {
        requirePublic(remote);
        return delegate.createSocket(remote, port);
    }

    @Override
    public Socket createSocket(InetAddress remote,
        int port,
        InetAddress local,
        int localPort) throws IOException {
        requirePublic(remote);
        return delegate.createSocket(remote, port, local, localPort);
    }
}
