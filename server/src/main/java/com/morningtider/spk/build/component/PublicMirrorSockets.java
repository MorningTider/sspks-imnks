package com.morningtider.spk.build.component;

import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;

/**
 * 对管理员动态登记的公网镜像复核实际连接地址。使用 JVM 的默认 TLS 和主机名验证。
 */
public final class PublicMirrorSockets extends SSLSocketFactory {

    static final PublicMirrorSockets INSTANCE = new PublicMirrorSockets(BuildErrorCode.BUILD_MIRROR_ADDRESS);
    private static final PublicMirrorSockets TOOLCHAIN =
        new PublicMirrorSockets(BuildErrorCode.TOOLCHAIN_PUBLIC_ADDRESS);
    private final BuildErrorCode invalid;
    private final SSLSocketFactory delegate =
        (SSLSocketFactory) SSLSocketFactory.getDefault();

    private PublicMirrorSockets(BuildErrorCode invalid) {
        this.invalid = invalid;
    }

    /**
     * 仅为平台管理员登记的公开工具目录建立直连。所有域名解析结果和 TLS 对端均须为公网地址。
     *
     * @param target 由目录协议确定的请求地址
     * @param proxy 本次实际出口
     * @return 未连接的 HTTPS 请求
     * @throws IOException 无法解析域名或建立请求
     */
    public static HttpsURLConnection openToolchain(URI target,
        Proxy proxy) throws IOException {
        if (proxy != Proxy.NO_PROXY) throw new BuildException(BuildErrorCode.TOOLCHAIN_PUBLIC_DIRECT);
        if (!"https".equals(target.getScheme()) ||
            target.getHost() == null ||
            !target.getHost().matches("[a-z0-9.-]+[.][a-z][a-z0-9-]*") ||
            !target.getHost().equals(target.getRawAuthority()) ||
            target.getRawFragment() != null) {
            throw new BuildException(BuildErrorCode.TOOLCHAIN_PUBLIC_ADDRESS);
        }
        requirePublicHost(target.getHost());
        HttpsURLConnection connection = (HttpsURLConnection) target
            .toURL()
            .openConnection(Proxy.NO_PROXY);
        connection.setSSLSocketFactory(TOOLCHAIN);
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        return connection;
    }

    /**
     * 任何一条 DNS 记录指向非公网地址时拒绝访问。
     *
     * @param host 已核准的目录或下载域名
     * @throws UnknownHostException 无法解析域名
     */
    public static void requirePublicHost(String host) throws UnknownHostException {
        for (InetAddress address : InetAddress.getAllByName(host)) {
            TOOLCHAIN.check(address);
        }
    }

    static void requirePublic(InetAddress address) {
        INSTANCE.check(address);
    }

    private void check(InetAddress address) {
        byte[] ip = address.getAddress();
        int a = Byte.toUnsignedInt(ip[0]);
        int b = Byte.toUnsignedInt(ip[1]);
        int c = Byte.toUnsignedInt(ip[2]);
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
                    (a == 192 && b == 0 && (c == 0 || c == 2)) ||
                    (a == 192 && b == 88 && c == 99) ||
                    (a == 198 && b == 51 && c == 100) ||
                    (a == 203 && b == 0 && c == 113))) ||
            (ip.length == 16 &&
                ((a & 224) != 32 ||
                    (a == 32 && b == 2) ||
                    (a == 32 && b == 1 && c < 2) ||
                    (a == 32 && b == 1 && c == 13 && ip[3] == (byte) 184) ||
                    (a == 63 && b == 255 && c < 16)))) {
            throw new BuildException(invalid);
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

    // HttpsURLConnection 先连接 TCP，再把已连接的套接字交给下方的 TLS 包装方法。
    // 对传入 connect 的实际地址再校验一次，避免 DNS 在预检后改变。
    @Override
    public Socket createSocket() {
        return new Socket(Proxy.NO_PROXY) {
            @Override
            public void connect(SocketAddress endpoint,
                int timeout) throws IOException {
                if (!(endpoint instanceof InetSocketAddress target) ||
                    target.isUnresolved()) {
                    throw new UnknownHostException();
                }
                check(target.getAddress());
                super.connect(target, timeout);
            }
        };
    }

    @Override
    public Socket createSocket(Socket socket,
        String host,
        int port,
        boolean close) throws IOException {
        try {
            check(socket.getInetAddress());
        } catch (BuildException error) {
            socket.close();
            throw error;
        }
        return delegate.createSocket(socket, host, port, close);
    }

    @Override
    public Socket createSocket(String host, int port) throws IOException {
        return createSocket(host, port, null, 0);
    }

    @Override
    public Socket createSocket(String host,
        int port,
        InetAddress local,
        int localPort) throws IOException {
        Socket socket = createSocket();
        try {
            if (local != null || localPort != 0) socket.bind(new InetSocketAddress(local, localPort));
            socket.connect(new InetSocketAddress(host, port), 5000);
            return createSocket(socket, host, port, true);
        } catch (IOException | RuntimeException failure) {
            socket.close();
            throw failure;
        }
    }

    @Override
    public Socket createSocket(InetAddress remote,
        int port) throws IOException {
        check(remote);
        return delegate.createSocket(remote, port);
    }

    @Override
    public Socket createSocket(InetAddress remote,
        int port,
        InetAddress local,
        int localPort) throws IOException {
        check(remote);
        return delegate.createSocket(remote, port, local, localPort);
    }
}
