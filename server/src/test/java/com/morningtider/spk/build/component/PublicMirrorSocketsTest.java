package com.morningtider.spk.build.component;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.morningtider.spk.build.exception.BuildException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 不发起实际请求，检查受管镜像站的 DNS 和连接地址约束。
 */
class PublicMirrorSocketsTest {

    @Test
    void rejectNonPublicDestinationsAndUnapprovedAuthority() {
        for (String address : List.of("localhost",
            "127.0.0.1",
            "10.2.3.4",
            "100.127.1.2",
            "192.0.2.1",
            "198.51.100.1",
            "203.0.113.1",
            "169.254.169.254",
            "::1",
            "fc00::1",
            "2001:db8::1")) {
            assertThrows(BuildException.class,
                () -> PublicMirrorSockets.requirePublicHost(address),
                address);
        }
        for (String uri : List.of("http://registry.example/",
            "https://registry.example:443/",
            "https://1.1.1.1/",
            "https://user@registry.example/",
            "https://registry.example/blob#fragment")) {
            assertThrows(BuildException.class, () ->
                PublicMirrorSockets.openToolchain(URI.create(uri),
                    Proxy.NO_PROXY));
        }
        assertDoesNotThrow(() ->
            PublicMirrorSockets.requirePublic(InetAddress.getByName("1.1.1.1")));
        assertDoesNotThrow(() ->
            PublicMirrorSockets.requirePublic(InetAddress.getByName("2606:4700:4700::1111")));
    }

    @Test
    void verifyActualDestinationBeforeConnecting() throws Exception {
        try (Socket socket = PublicMirrorSockets.INSTANCE.createSocket()) {
            assertThrows(BuildException.class, () ->
                socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(),
                        443),
                    1000));
            assertFalse(socket.isConnected());
        }
    }
}
