package com.morningtider.spk.device.component;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import com.morningtider.spk.device.dto.DeviceInventoryDto;
import com.morningtider.spk.device.dto.DeviceProbeDto;
import com.morningtider.spk.device.entity.DeviceDo;
import com.morningtider.spk.device.exception.DeviceErrorCode;
import com.morningtider.spk.device.exception.DeviceException;
import jakarta.annotation.Resource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * 对每个连接单独执行 SSH 身份核验。只读采集和 Agent 配置使用固定命令，不申请终端。
 */
@Component
public class DeviceSshClient {

    private static final int MAX_OUTPUT = 2 * 1024 * 1024;
    // 包括主备地址尝试和首次上报，预留时间在默认 120 秒反代超时前返回。
    private static final int SETUP_TIMEOUT_SECONDS = 110;
    private static final String INVENTORY = script("inventory.sh");
    private static final String PATHS = script("paths.sh");
    private static final String AGENT_PYTHON = script("agent_python.sh");

    @Resource
    private DeviceCredentials credentials;

    /**
     * 主机密钥交换后立即终止，既不解密也不提交登录凭证。
     *
     * @param row 启用的设备
     * @return 实际连接地址和公钥指纹
     */
    public DeviceProbeDto probe(DeviceDo row) {
        long start = System.nanoTime();
        Connection result = connect(row, true);
        return new DeviceProbeDto(result.host(),
            result.fingerprint(),
            Duration.ofNanos(System.nanoTime() - start).toMillis(),
            result.fingerprint().equals(row.getFingerprint()));
    }

    /**
     * 认证并交出已验证身份的 SSH 连接。调用者先检查操作授权并在结束时断开连接。
     *
     * @param row 已确认主机身份的设备
     * @return 当前会话
     */
    public Session openTrustedSession(DeviceDo row) {
        return connect(row, false).session();
    }

    /**
     * 读取当前系统信息及套件清单。
     *
     * @param row 已确认主机身份的设备
     * @return 实际连接地址和完整快照
     */
    public DeviceInventoryDto inventory(DeviceDo row) {
        Session session = openTrustedSession(row);
        return new DeviceInventoryDto(session.getHost(),
            DsmInventory.parse(read(session, row.getTimeoutSeconds(), INVENTORY)));
    }

    /**
     * 检查特定套件的相对数据路径。
     *
     * @param row 已确认主机身份的设备
     * @param packageId 套件标识
     * @param paths 组包修订中的相对路径
     * @return 各路径的状态
     */
    public Map<String, String> checkPaths(DeviceDo row,
        String packageId,
        List<String> paths) {
        String request = DsmInventory.pathRequest(packageId, paths) + PATHS;
        return DsmInventory.parsePaths(paths,
            read(openTrustedSession(row), row.getTimeoutSeconds(), request));
    }

    /**
     * 选择 DSM 或 Python 套件提供的可用解释器，在隔离模式下从标准输入运行 Agent 配置脚本。
     *
     * @param row 已授权设备
     * @param input 配置脚本及本次配对参数
     * @return 远端退出码，不采信远端输出
     */
    public int installAgent(DeviceDo row, byte[] input) {
        try {
            return timed(SETUP_TIMEOUT_SECONDS, () -> {
                Session session = openTrustedSession(row);
                try {
                    return runInstaller(session,
                        row.getTimeoutSeconds(),
                        input);
                } finally {
                    session.disconnect();
                }
            });
        } catch (JSchException | IOException failure) {
            throw new DeviceException(DeviceErrorCode.SETUP_FAILED, failure);
        }
    }

    private int runInstaller(Session session, int timeout, byte[] input)
        throws JSchException, InterruptedException
    {
        ChannelExec channel = (ChannelExec) session.openChannel("exec");
        try {
            channel.setCommand(AGENT_PYTHON);
            channel.setInputStream(new ByteArrayInputStream(input));
            channel.setOutputStream(OutputStream.nullOutputStream());
            channel.setErrStream(OutputStream.nullOutputStream());
            channel.connect(timeout * 1000);
            while (!channel.isClosed() && channel.getExitStatus() < 0)
                Thread.sleep(50);
            return channel.getExitStatus();
        } finally {
            channel.disconnect();
        }
    }

    private Connection connect(DeviceDo row, boolean probe) {
        if (!row.isEnabled()) throw new DeviceException(DeviceErrorCode.DISABLED);
        if (!probe && row.getFingerprint() == null) throw new DeviceException(DeviceErrorCode.UNTRUSTED);
        try {
            return attempt(row, row.getHost(), probe);
        } catch (DeviceException failure) {
            if (Thread.currentThread().isInterrupted() ||
                !canFallback(failure) ||
                row.getFallbackHost() == null ||
                row.getFallbackHost().isEmpty()) throw failure;
            return attempt(row, row.getFallbackHost(), probe);
        }
    }

    static boolean canFallback(DeviceException failure) {
        String code = failure.getErrorCode();
        return (DeviceErrorCode.UNREACHABLE.getCode().equals(code) ||
            DeviceErrorCode.TIMEOUT.getCode().equals(code));
    }

    private Connection attempt(DeviceDo row, String host, boolean probe) {
        DeviceHostKeys keys = new DeviceHostKeys(probe ? null : row.getFingerprint());
        JSch ssh = new JSch();
        Session session = null;
        boolean opened = false;
        try {
            session = ssh.getSession(row.getUsername(), host, row.getPort());
            session.setHostKeyRepository(keys);
            session.setConfig("StrictHostKeyChecking", "yes");
            session.setConfig("PreferredAuthentications", "none");
            if (!probe) {
                String secret = credentials.decrypt(row);
                if ("PRIVATE_KEY".equals(row.getAuthType())) {
                    DeviceCredentials.loadIdentity(ssh, secret);
                    session.setConfig("PreferredAuthentications", "publickey");
                } else {
                    session.setConfig("PreferredAuthentications", "password");
                    session.setPassword(secret);
                }
            }
            Session connecting = session;
            int timeout = row.getTimeoutSeconds();
            timed(timeout, () -> {
                connecting.connect(timeout * 1000);
                return null;
            });
            if (probe || !row.getFingerprint().equals(keys.fingerprint())) throw new DeviceException(DeviceErrorCode.MISMATCH);
            opened = true;
            return new Connection(host, keys.fingerprint(), session);
        } catch (JSchException e) {
            if (keys.fingerprint() != null) {
                if (probe) return new Connection(host,
                    keys.fingerprint(),
                    null);
                if (!keys.fingerprint().equals(row.getFingerprint())) throw new DeviceException(DeviceErrorCode.MISMATCH, e);
                throw new DeviceException(DeviceErrorCode.AUTH, e);
            }
            throw new DeviceException(DeviceErrorCode.UNREACHABLE, e);
        } catch (IOException e) {
            throw new DeviceException(DeviceErrorCode.UNREACHABLE, e);
        } finally {
            if (!opened && session != null) session.disconnect();
            ssh.getIdentityRepository().removeAll();
        }
    }

    private String read(Session session, int timeout, String request) {
        try {
            return timed(timeout, () -> {
                ChannelExec channel = (ChannelExec) session.openChannel("exec");
                channel.setCommand("sh -s");
                channel.setInputStream(new ByteArrayInputStream(request.getBytes(StandardCharsets.UTF_8)));
                channel.setErrStream(OutputStream.nullOutputStream());
                try (InputStream response = channel.getInputStream()) {
                    channel.connect(timeout * 1000);
                    byte[] body = response.readNBytes(MAX_OUTPUT + 1);
                    if (body.length > MAX_OUTPUT) throw new DeviceException(DeviceErrorCode.SNAPSHOT);
                    while (!channel.isClosed() && channel.getExitStatus() < 0)
                        Thread.sleep(10);
                    int status = channel.getExitStatus();
                    if (status == 77 || status == 126) throw new DeviceException(DeviceErrorCode.FORBIDDEN);
                    if (status != 0) throw new DeviceException(DeviceErrorCode.SNAPSHOT);
                    return new String(body, StandardCharsets.UTF_8);
                } finally {
                    channel.disconnect();
                }
            });
        } catch (JSchException e) {
            throw new DeviceException(DeviceErrorCode.FORBIDDEN, e);
        } catch (IOException e) {
            throw new DeviceException(DeviceErrorCode.SNAPSHOT, e);
        } finally {
            session.disconnect();
        }
    }

    private static <T> T timed(int seconds, Callable<T> task)
        throws JSchException, IOException
    {
        FutureTask<T> job = new FutureTask<>(task);
        Thread.startVirtualThread(job);
        try {
            return job.get(seconds, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            job.cancel(true);
            throw new DeviceException(DeviceErrorCode.TIMEOUT, e);
        } catch (InterruptedException e) {
            job.cancel(true);
            Thread.currentThread().interrupt();
            throw new DeviceException(DeviceErrorCode.TIMEOUT, e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof DeviceException failure) throw failure;
            if (cause instanceof SocketTimeoutException ||
                cause.getCause() instanceof SocketTimeoutException ||
                (cause instanceof JSchException &&
                    String.valueOf(cause.getMessage())
                        .toLowerCase(Locale.ROOT)
                        .contains("timeout"))) {
                throw new DeviceException(DeviceErrorCode.TIMEOUT, cause);
            }
            if (cause instanceof JSchException ssh) throw ssh;
            if (cause instanceof IOException io) throw io;
            throw new DeviceException(DeviceErrorCode.SNAPSHOT, cause);
        }
    }

    private static String script(String name) {
        try {
            return new ClassPathResource("device/" + name).getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new DeviceException(DeviceErrorCode.SNAPSHOT, e);
        }
    }

    private record Connection(String host,
        String fingerprint,
        Session session) {}
}
