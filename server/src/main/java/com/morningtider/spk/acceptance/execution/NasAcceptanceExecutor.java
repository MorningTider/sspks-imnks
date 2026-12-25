package com.morningtider.spk.acceptance.execution;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import com.morningtider.spk.acceptance.dto.AcceptancePolicy;
import com.morningtider.spk.acceptance.dto.AcceptanceStatus.Check;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.device.component.DeviceSshClient;
import com.morningtider.spk.device.entity.DeviceDo;
import com.morningtider.spk.device.exception.DeviceException;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.stereotype.Component;

/**
 * 在已授权、已固定 SSH 主机身份的测试机执行单次验收。每个持久操作都要重新获得调度方许可。
 */
@Component
public class NasAcceptanceExecutor {

    private static final String COMMAND =
        "sudo -n -- /usr/local/sbin/sspks-acceptance";

    @Resource
    private DeviceSshClient ssh;

    @Resource
    private AgentBridge bridge;

    /**
     * 固定设备、策略和制品信息。runId 为每个设备验收任务的唯一编号，断线复核沿用同一编号。
     */
    public record Request(DeviceDo device,
        AcceptancePolicy policy,
        Path spk,
        String packageId,
        String version,
        String sha256,
        String runId) {}

    /**
     * 执行一轮新装或升级。不会重新安装已在目标版本上的套件。
     *
     * @param request 经预检的任务
     * @param beforeMutation 复核取消、互斥和授权的回调，抛出异常立即停止发送许可
     * @return 各项检查，缺失证据或连接中断时不放行
     */
    public List<Check> execute(Request request, Runnable beforeMutation) {
        if (beforeMutation == null) throw new IllegalArgumentException("必须提供设备授权检查");
        return perform(request, beforeMutation);
    }

    /**
     * 读取中断任务在 NAS 上的收据及实际状态。既不补做变更，也不自动判定整轮通过。
     *
     * @param request 原任务
     * @return 只读复核结果
     */
    public List<Check> review(Request request) {
        return perform(request, null);
    }

    private List<Check> perform(Request request, Runnable permit) {
        List<Check> checks = new ArrayList<>();
        if (!valid(request)) {
            return List.of(new Check("测试设备与策略",
                    "已授权测试机及有效验收参数",
                    "设备或参数不符",
                    "BLOCKED"));
        }
        long deadline =
            System.nanoTime() +
            Duration.ofSeconds(request.policy().timeoutSeconds()).toNanos();
        if (permit != null) {
            try {
                if (!verified(request)) {
                    return List.of(new Check("候选 SPK",
                            "包名、版本和摘要一致",
                            "内容不匹配",
                            "BLOCKED"));
                }
            } catch (IOException e) {
                return List.of(new Check("候选 SPK",
                        "可读取且格式有效",
                        "无法校验",
                        "BLOCKED"));
            }
        } else {
            checks.add(new Check("断线复核",
                    "人工核实中断现场",
                    "未重新安装、启动或清理",
                    "UNKNOWN"));
        }
        if (viaAgent(request.device())) {
            try {
                bridge.execute(request.device(),
                    new NasProtocol(request, checks, permit, deadline),
                    deadline);
            } catch (IOException e) {
                checks.add(new Check("Agent 验收通道",
                        "单次授权和回传完整",
                        "连接中断或超时，需只读复核",
                        "UNKNOWN"));
            }
            return List.copyOf(checks);
        }
        Session session;
        try {
            session = ssh.openTrustedSession(request.device());
        } catch (DeviceException e) {
            checks.add(new Check("设备连接",
                    "SSH 主机身份一致且认证成功",
                    "连接未建立 " + e.getErrorCode(),
                    "UNKNOWN"));
            return List.copyOf(checks);
        }
        Thread watchdog = Thread.startVirtualThread(() -> {
            try {
                Thread.sleep(Duration.ofNanos(Math.max(0L, deadline - System.nanoTime())));
                session.disconnect();
            } catch (InterruptedException finished) {
                Thread.currentThread().interrupt();
            }
        });
        try {
            ChannelExec channel = (ChannelExec) session.openChannel("exec");
            channel.setCommand(COMMAND);
            channel.setErrStream(OutputStream.nullOutputStream());
            try (InputStream in = channel.getInputStream();
                OutputStream out = channel.getOutputStream()) {
                channel.connect(request.device().getTimeoutSeconds() * 1000);
                new NasProtocol(request, checks, permit, deadline).exchange(in,
                    out);
                while (!channel.isClosed() && System.nanoTime() < deadline)
                    Thread.sleep(10);
                if (channel.getExitStatus() != 0) throw new IOException();
            } finally {
                channel.disconnect();
            }
        } catch (JSchException | IOException e) {
            checks.add(new Check("执行通道",
                    "脚本、收据和结果完整",
                    System.nanoTime() >= deadline
                        ? "验收超时，需只读复核"
                        : "连接中断、脚本不可用或响应缺失",
                    "UNKNOWN"));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            checks.add(new Check("执行通道",
                    "验收结束",
                    "已中断，需只读复核",
                    "UNKNOWN"));
        } finally {
            watchdog.interrupt();
            session.disconnect();
        }
        return List.copyOf(checks);
    }

    private boolean verified(Request request) throws IOException {
        Path file = request.spk();
        if (file == null ||
            !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return false;
        try (InputStream input = Files.newInputStream(file,
                LinkOption.NOFOLLOW_LINKS)) {
            if (!request.sha256().equals(DigestUtils.sha256Hex(input))) return false;
        }
        Map<String, String> info = SpkInspector.inspect(file);
        return (request.packageId().equals(info.get("package")) &&
            request.version().equals(info.get("version")));
    }

    private boolean viaAgent(DeviceDo device) {
        return bridge != null && bridge.selected(device.getId());
    }

    private boolean valid(Request request) {
        if (request == null ||
            request.device() == null ||
            request.policy() == null) return false;
        DeviceDo row = request.device();
        AcceptancePolicy policy = request.policy();
        if (!row.isEnabled() ||
            !"TEST".equals(row.getEnvironment()) ||
            (!viaAgent(row) &&
                (row.getFingerprint() == null ||
                    row.getFingerprint().isBlank() ||
                    row.getCiphertext() == null ||
                    row.getCiphertext().isBlank() ||
                    row.getUsername() == null ||
                    row.getUsername().isBlank())) ||
            row.getTimeoutSeconds() < 1 ||
            row.getTimeoutSeconds() > 120 ||
            row.getId() == null ||
            row.getId().isBlank() ||
            !policy.valid() ||
            (policy.deviceId() != null
                ? !row.getId().equals(policy.deviceId())
                : !policy.groupName().equals(row.getGroupName()))) return false;
        try {
            if (request.runId() == null ||
                !UUID.fromString(request.runId())
                    .toString()
                    .equals(request.runId())) return false;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
        return (request.packageId() != null &&
            request.packageId().matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}") &&
            request.version() != null &&
            request.version().length() <= 128 &&
            SpkVersion.isNumeric(request.version()) &&
            request.sha256() != null &&
            request.sha256().matches("[a-f0-9]{64}") &&
            (policy.baseline() == null ||
                SpkVersion.compare(request.version(), policy.baseline()) > 0));
    }
}
