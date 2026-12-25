package com.morningtider.spk.device.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.Session;
import com.morningtider.spk.device.entity.DeviceDo;
import com.morningtider.spk.device.exception.DeviceErrorCode;
import com.morningtider.spk.device.exception.DeviceException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.List;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;

/**
 * 验证 NAS 配置来源、证书边界和 SSH 固定命令，全程使用本地模拟连接。
 */
class DeviceAgentInstallerTest {

    @Test
    void onlyAbsoluteHttpsServiceRootsAreAccepted() {
        assertEquals("https://service.example",
            DeviceAgentInstaller.root("https://service.example/"));
        assertEquals("https://[::1]:9443",
            DeviceAgentInstaller.root("https://[::1]:9443"));
        for (String url : List.of("",
            "https://",
            "http://service.example",
            "https://me@service.example",
            "https://example.org/api",
            "https://example.org/?a",
            "https://example.org/#test",
            "https://example.org:",
            "https://example.org:0",
            "https://example.org:70000",
            "https://example.org/;")) {
            DeviceException failure = assertThrows(DeviceException.class, () ->
                DeviceAgentInstaller.root(url));
            assertEquals(DeviceErrorCode.SETUP_URL.getCode(),
                failure.getErrorCode());
        }
    }

    @Test
    void onlyCompletePublicCertificatesCanBeTransferred(@TempDir Path directory) throws Exception {
        TrustManagerFactory manager = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        manager.init((KeyStore) null);
        X509Certificate certificate = ((X509TrustManager) manager.getTrustManagers()[0]).getAcceptedIssuers()[0];
        String pem =
            "-----BEGIN CERTIFICATE-----\n" +
            Base64.getMimeEncoder().encodeToString(certificate.getEncoded()) +
            "\n-----END CERTIFICATE-----\n";
        Path ca = directory.resolve("agent.pem");
        assertEquals("", DeviceAgentInstaller.certificates(""));
        Files.writeString(ca, pem + pem);
        assertEquals(pem + pem,
            DeviceAgentInstaller.certificates(ca.toString()));
        for (String invalid : List.of("",
            pem +
                "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----",
            "-----BEGIN CERTIFICATE-----\nAAAA\n-----END CERTIFICATE-----",
            "metadata\n" + pem)) {
            Files.writeString(ca, invalid);
            DeviceException failure = assertThrows(DeviceException.class, () ->
                DeviceAgentInstaller.certificates(ca.toString()));
            assertEquals(DeviceErrorCode.SETUP_CA.getCode(),
                failure.getErrorCode());
        }
    }

    @Test
    void sshUsesFixedCommandAndReturnsOnlyStatus() throws Exception {
        DeviceSshClient ssh = spy(new DeviceSshClient());
        Session session = mock(Session.class);
        ChannelExec channel = mock(ChannelExec.class);
        DeviceDo target = new DeviceDo();
        target.setTimeoutSeconds(3);
        doReturn(session).when(ssh).openTrustedSession(target);
        when(session.openChannel("exec")).thenReturn(channel);
        when(channel.isClosed()).thenReturn(true);
        when(channel.getExitStatus()).thenReturn(17);
        String input = "python-input";
        assertEquals(17,
            ssh.installAgent(target, input.getBytes(StandardCharsets.UTF_8)));
        verify(channel).setCommand(new ClassPathResource("device/agent_python.sh").getContentAsString(StandardCharsets.UTF_8));
        ArgumentCaptor<InputStream> fromClient = ArgumentCaptor.forClass(InputStream.class);
        verify(channel).setInputStream(fromClient.capture());
        assertEquals(input,
            new String(fromClient.getValue().readAllBytes(),
                StandardCharsets.UTF_8));
        verify(channel).setErrStream(any());
        verify(channel).setOutputStream(any());
        verify(channel).disconnect();
        verify(session).disconnect();
    }
}
