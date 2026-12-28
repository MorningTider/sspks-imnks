package com.morningtider.spk.device.component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.device.dto.DeviceCollectorDto.State;
import com.morningtider.spk.device.entity.DeviceDo;
import com.morningtider.spk.device.exception.DeviceErrorCode;
import com.morningtider.spk.device.exception.DeviceException;
import jakarta.annotation.Resource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * 只向受信任的设备发送随平台分发的 Agent、公开证书和服务端设定的回连地址。
 */
@Component
public class DeviceAgentInstaller {

    private static final int MAX_CA_BYTES = 1024 * 1024;
    private static final Pattern PEM = Pattern.compile("\\s*-----BEGIN CERTIFICATE-----([A-Za-z0-9+/=\\s]++)-----END CERTIFICATE-----\\s*");

    @Value("${SPK_AGENT_PUBLIC_URL:${platform.repository-base-url:}}")
    private String endpoint;

    @Value("${SPK_AGENT_CA_FILE:}")
    private String caFile;

    @Resource
    private DeviceSshClient ssh;

    @Resource
    private ObjectMapper json;

    /**
     * 使用与安装时相同的解释器和检查逻辑，仅发送脚本和设备标识。
     *
     * @param target 已启用并已信任的设备
     */
    public void check(DeviceDo target) {
        try {
            String input =
                script("setup_agent.py") +
                "\ncheck(" +
                json.writeValueAsString(target.getId()) +
                ")\n";
            int status = ssh.installAgent(target,
                input.getBytes(StandardCharsets.UTF_8));
            if (status != 0) throw new DeviceException(error(status));
        } catch (IOException failure) {
            throw new DeviceException(DeviceErrorCode.SETUP_FAILED, failure);
        }
    }

    /**
     * 签发配对码之前，检查服务端配置及内置文件。
     *
     * @return 可发送给设备的公开配置和脚本
     */
    public Source prepare() {
        try {
            return new Source(root(endpoint),
                certificates(caFile),
                script("setup_agent.py"),
                script("sspks_agent.py"),
                script("inventory.sh"));
        } catch (IOException failure) {
            throw new DeviceException(DeviceErrorCode.SETUP_FAILED, failure);
        }
    }

    /**
     * 一次性配对码只通过 SSH 标准输入传递，不经命令行或环境变量。
     *
     * @param target 已授权的设备
     * @param source 服务端验证的配置和脚本
     * @param code 本次配对码，已绑定时为空
     * @param repairEmpty 是否已授权收紧本账号持有的空 Agent 目录
     */
    public void install(DeviceDo target,
        Source source,
        String code,
        boolean repairEmpty) {
        ObjectNode config = json
            .createObjectNode()
            .put("device", target.getId())
            .put("url", source.url())
            .put("ca", source.ca())
            .put("code", code)
            .put("agent", source.agent())
            .put("inventory", source.inventory());
        if (repairEmpty && !code.isEmpty()) {
            config.put("repairEmpty", true);
        }
        int status = execute(target, source.installer(), "install", config);
        if (status != 0) throw new DeviceException(error(status));
    }

    /**
     * 只允许内置采集脚本。比对时仅发送目标摘要和身份信息，升级不签发新的配对码。
     *
     * @param target 经管理员重新确认的设备
     * @param upgrade 是否允许替换不同版本
     * @return 设备执行结果和当前平台脚本摘要，成功升级仍需复核回连
     */
    public CollectorResult collector(DeviceDo target, boolean upgrade) {
        try {
            String inventory = script("inventory.sh");
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(inventory.getBytes(StandardCharsets.UTF_8)));
            ObjectNode config = json
                .createObjectNode()
                .put("device", target.getId())
                .put("url", root(endpoint))
                .put("sha256", digest)
                .put("upgrade", upgrade);
            if (upgrade) {
                config
                    .put("inventory", inventory)
                    .put("agent", script("sspks_agent.py"));
            }
            int status = execute(target,
                script("setup_agent.py"),
                "collector",
                config);
            if (status == 0) return new CollectorResult(State.CURRENT, digest);
            if (!upgrade && status == 32) return new CollectorResult(State.UPDATE_AVAILABLE,
                digest);
            if (upgrade && status == 33) return new CollectorResult(State.UPDATED,
                digest);
            throw new DeviceException(switch (status) {
                    case 34 -> DeviceErrorCode.COLLECTOR_UNMANAGED;
                    case 35 -> DeviceErrorCode.COLLECTOR_RESTORED;
                    case 36 -> DeviceErrorCode.COLLECTOR_RECOVERY;
                    case 37 -> DeviceErrorCode.SETUP_BUSY;
                    case -1, 32, 33 -> DeviceErrorCode.COLLECTOR_UNCONFIRMED;
                    default -> error(status);
                });
        } catch (IOException | NoSuchAlgorithmException failure) {
            throw new DeviceException(DeviceErrorCode.SETUP_FAILED, failure);
        }
    }

    private int execute(DeviceDo target,
        String installer,
        String action,
        ObjectNode config) {
        try {
            String encoded = Base64.getEncoder().encodeToString(json.writeValueAsBytes(config));
            byte[] input = (installer +
                "\n" +
                action +
                "('" +
                encoded +
                "')\n").getBytes(StandardCharsets.UTF_8);
            return ssh.installAgent(target, input);
        } catch (JsonProcessingException failure) {
            throw new DeviceException(DeviceErrorCode.SETUP_FAILED, failure);
        }
    }

    /** SSH 比对或替换结果，仅含约定状态和平台版本摘要。 */
    public record CollectorResult(State state, String sha256) {}

    private static String script(String name) throws IOException {
        return new ClassPathResource("device/" + name).getContentAsString(StandardCharsets.UTF_8);
    }

    static String root(String value) {
        try {
            URI uri = new URI(value.trim());
            if (!"https".equals(uri.getScheme()) ||
                uri.getHost() == null ||
                uri.getRawUserInfo() != null ||
                uri.getRawQuery() != null ||
                uri.getRawFragment() != null ||
                uri.getPort() == 0 ||
                uri.getPort() > 65535 ||
                uri.getRawAuthority().endsWith(":") ||
                uri.getRawAuthority().contains("%") ||
                (!uri.getRawPath().isEmpty() && !"/".equals(uri.getRawPath()))) throw new DeviceException(DeviceErrorCode.SETUP_URL);
            return "https://" + uri.getRawAuthority();
        } catch (URISyntaxException failure) {
            throw new DeviceException(DeviceErrorCode.SETUP_URL, failure);
        }
    }

    static String certificates(String file) {
        if (file.isBlank()) return "";
        try {
            Path path = Path.of(file);
            if (!Files.isRegularFile(path)) throw new DeviceException(DeviceErrorCode.SETUP_CA);
            byte[] bytes;
            try (InputStream input = Files.newInputStream(path)) {
                bytes = input.readNBytes(MAX_CA_BYTES + 1);
            }
            if (bytes.length == 0 || bytes.length > MAX_CA_BYTES) throw new DeviceException(DeviceErrorCode.SETUP_CA);
            String text = new String(bytes, StandardCharsets.US_ASCII);
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            Matcher matcher = PEM.matcher(text);
            int offset = 0;
            while (offset < text.length()) {
                if (!matcher.region(offset, text.length()).lookingAt()) throw new DeviceException(DeviceErrorCode.SETUP_CA);
                byte[] der = Base64.getMimeDecoder().decode(matcher.group(1));
                Certificate certificate = factory.generateCertificate(new ByteArrayInputStream(der));
                if (!Arrays.equals(der, certificate.getEncoded())) throw new DeviceException(DeviceErrorCode.SETUP_CA);
                offset = matcher.end();
            }
            return text;
        } catch (IOException
            | IllegalArgumentException
            | CertificateException failure) {
            throw new DeviceException(DeviceErrorCode.SETUP_CA, failure);
        }
    }

    private static DeviceErrorCode error(int status) {
        return switch (status) {
            case 10 -> DeviceErrorCode.SETUP_PYTHON;
            case 19 -> DeviceErrorCode.SETUP_PYTHON_VERSION;
            case 20 -> DeviceErrorCode.SETUP_PYTHON_RUNTIME;
            case 21, 126 -> DeviceErrorCode.SETUP_PYTHON_PERMISSION;
            case 11 -> DeviceErrorCode.SETUP_DIRECTORY;
            case 22 -> DeviceErrorCode.SETUP_HOME;
            case 23 -> DeviceErrorCode.SETUP_PATH_CONFLICT;
            case 24 -> DeviceErrorCode.SETUP_OWNER;
            case 25 -> DeviceErrorCode.SETUP_ACCESS;
            case 26 -> DeviceErrorCode.SETUP_READ_ONLY;
            case 27 -> DeviceErrorCode.SETUP_CAPACITY;
            case 28 -> DeviceErrorCode.SETUP_STORAGE;
            case 29 -> DeviceErrorCode.SETUP_LINK;
            case 30 -> DeviceErrorCode.SETUP_SHARED_BASE;
            case 31 -> DeviceErrorCode.SETUP_SHARED_DEVICE;
            case 12 -> DeviceErrorCode.SETUP_IDENTITY;
            case 13 -> DeviceErrorCode.SETUP_TLS;
            case 14 -> DeviceErrorCode.SETUP_NETWORK;
            case 15 -> DeviceErrorCode.SETUP_PAIR;
            case 16 -> DeviceErrorCode.SETUP_REPORT;
            case 17 -> DeviceErrorCode.SETUP_START;
            case 18 -> DeviceErrorCode.SETUP_RUNNING;
            default -> DeviceErrorCode.SETUP_FAILED;
        };
    }

    /**
     * 已验证的公开配置及内置源文件，不含配对码。
     */
    public record Source(String url,
        String ca,
        String installer,
        String agent,
        String inventory) {}
}
