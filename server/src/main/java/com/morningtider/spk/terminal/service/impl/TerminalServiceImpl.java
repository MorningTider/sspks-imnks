package com.morningtider.spk.terminal.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import com.morningtider.spk.device.component.DeviceSshClient;
import com.morningtider.spk.device.dto.DeviceConnectionChanged;
import com.morningtider.spk.device.entity.DeviceDo;
import com.morningtider.spk.device.mapper.DeviceMapper;
import com.morningtider.spk.projectaccess.dto.MemberTerminalRevoked;
import com.morningtider.spk.projectaccess.mapper.MemberAccessMapper;
import com.morningtider.spk.terminal.dto.TerminalDto;
import com.morningtider.spk.terminal.dto.TerminalDto.Authorization;
import com.morningtider.spk.terminal.entity.TerminalAuditDo;
import com.morningtider.spk.terminal.exception.TerminalErrorCode;
import com.morningtider.spk.terminal.exception.TerminalException;
import com.morningtider.spk.terminal.mapper.TerminalAuditMapper;
import com.morningtider.spk.terminal.service.TerminalService;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpSessionBindingEvent;
import jakarta.servlet.http.HttpSessionBindingListener;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.stereotype.Service;

/** 授权与一个浏览器会话、一个账号和指定设备绑定，服务器不落盘保存终端正文。 */
@Service
public class TerminalServiceImpl implements TerminalService {

    private static final long IDLE_MS = 10 * 60 * 1000L;
    private static final long HEARTBEAT_MS = 45000L;
    private static final long MAX_LIFETIME_MS = 60 * 60 * 1000L;
    private final Map<String, Connection> active = new ConcurrentHashMap<>();

    @Resource
    private DeviceMapper devices;

    @Resource
    private DeviceSshClient ssh;

    @Resource
    private TerminalAuditMapper audit;

    @Resource
    private AuthenticationManager accountAuthenticationManager;

    @Resource
    private MemberAccessMapper members;

    @Override
    public TerminalDto open(HttpSession session,
        String actor,
        String deviceId,
        Authorization authorization) {
        if (!administrator(actor) && !members.terminal(actor, deviceId)) throw new TerminalException(TerminalErrorCode.DENIED);
        DeviceDo target = devices.selectById(deviceId);
        if (target == null) throw new TerminalException(TerminalErrorCode.DENIED);
        TerminalAuditDo entry = new TerminalAuditDo();
        entry.setId(UUID.randomUUID().toString());
        entry.setActor(actor);
        entry.setDeviceId(deviceId);
        entry.setTarget(target.getUsername() +
                "@" +
                target.getHost() +
                ":" +
                target.getPort());
        entry.setEnvironment(target.getEnvironment());
        entry.setStartedAt(System.currentTimeMillis());
        boolean allowed = authorized(actor, target, authorization);
        entry.setOutcome(allowed ? "OPEN" : "DENIED");
        if (!allowed) entry.setEndedAt(entry.getStartedAt());
        audit.insert(entry);
        if (!allowed) throw new TerminalException(TerminalErrorCode.DENIED);
        Connection connection = new Connection(target, entry, session.getId());
        if (active.putIfAbsent(deviceId, connection) != null) {
            finish(entry, "BUSY");
            throw new TerminalException(TerminalErrorCode.BUSY);
        }
        try {
            session.setAttribute(binding(deviceId),
                new SessionBinding(deviceId, connection.id));
            connection.requireAccess();
            connection.start();
            connection.requireAccess();
            return new TerminalDto(connection.id,
                connection.remote.getHost(),
                new byte[0],
                false);
        } catch (JSchException | IOException failure) {
            connection.end("FAILED");
            throw new TerminalException(TerminalErrorCode.CONNECT);
        } catch (RuntimeException failure) {
            connection.end("FAILED");
            throw failure;
        }
    }

    private boolean authorized(String actor,
        DeviceDo target,
        Authorization authorization) {
        if (authorization == null ||
            authorization.password() == null ||
            authorization.password().isEmpty() ||
            !target.isEnabled() ||
            target.getCiphertext() == null ||
            target.getFingerprint() == null ||
            !target.getFingerprint().equals(authorization.fingerprint()) ||
            !target.getHost().equals(authorization.host()) ||
            target.getPort() != authorization.port() ||
            !target.getUsername().equals(authorization.username()) ||
            !target.getEnvironment().equals(authorization.environment()) ||
            (!"TEST".equals(target.getEnvironment()) &&
                !authorization.productionConfirmed())) return false;
        try {
            Authentication confirmed =
                accountAuthenticationManager.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(actor,
                        authorization.password()));
            return (confirmed.isAuthenticated() &&
                actor.equals(confirmed.getName()) &&
                confirmed
                    .getAuthorities()
                    .stream()
                    .anyMatch(role ->
                            "ROLE_ADMIN".equals(role.getAuthority()) ||
                            ("ROLE_USER".equals(role.getAuthority()) &&
                                members.terminal(actor, target.getId()))));
        } catch (AuthenticationException failure) {
            return false;
        }
    }

    private boolean administrator(String actor) {
        return "ADMIN".equals(members.account(actor));
    }

    @Override
    public TerminalDto exchange(HttpSession session,
        String actor,
        String deviceId,
        String id,
        int cols,
        int rows,
        String input) {
        if (cols < 2 ||
            cols > 600 ||
            rows < 1 ||
            rows > 300 ||
            input == null ||
            input.length() > 8192) throw new TerminalException(TerminalErrorCode.INVALID);
        Connection connection = owned(session, actor, deviceId, id);
        try {
            return connection.transfer(cols, rows, input);
        } catch (IOException failure) {
            connection.end("FAILED");
            throw new TerminalException(TerminalErrorCode.CONNECT);
        }
    }

    private static String binding(String deviceId) {
        return "sspks.terminal." + deviceId;
    }

    private Connection owned(HttpSession session,
        String actor,
        String deviceId,
        String id) {
        Connection connection = active.get(deviceId);
        if (connection == null ||
            !connection.id.equals(id) ||
            !connection.sessionId.equals(session.getId()) ||
            !connection.entry.getActor().equals(actor) ||
            !(session.getAttribute(binding(deviceId)) instanceof
                SessionBinding bound) ||
            !id.equals(bound.id)) throw new TerminalException(TerminalErrorCode.CLOSED);
        return connection;
    }

    @Override
    public void close(HttpSession session,
        String actor,
        String deviceId,
        String id) {
        owned(session, actor, deviceId, id).end("CLOSED");
    }

    @Override
    public void revoke(String deviceId, String auditId, String actor) {
        if (!administrator(actor)) throw new TerminalException(TerminalErrorCode.DENIED);
        Connection connection = active.get(deviceId);
        if (connection == null || !connection.entry.getId().equals(auditId)) throw new TerminalException(TerminalErrorCode.CLOSED);
        connection.end("REVOKED");
    }

    @Override
    public List<TerminalDto.Audit> history(String deviceId) {
        return audit
            .selectList(Wrappers.<TerminalAuditDo>lambdaQuery()
                    .eq(TerminalAuditDo::getDeviceId, deviceId)
                    .last("ORDER BY ended_at IS NULL DESC, started_at DESC, rowid DESC LIMIT 30"))
            .stream()
            .map(e ->
                new TerminalDto.Audit(e.getId(),
                    e.getActor(),
                    e.getTarget(),
                    e.getEnvironment(),
                    e.getStartedAt(),
                    e.getEndedAt(),
                    e.getOutcome()))
            .toList();
    }

    /** 服务重启后旧会话不允许复用。 */
    @EventListener(ApplicationReadyEvent.class)
    public void retireInterrupted() {
        audit.update(null,
            Wrappers.<TerminalAuditDo>lambdaUpdate()
                .isNull(TerminalAuditDo::getEndedAt)
                .lt(TerminalAuditDo::getStartedAt, startedAt)
                .set(TerminalAuditDo::getEndedAt, startedAt)
                .set(TerminalAuditDo::getOutcome, "INTERRUPTED"));
    }

    private final long startedAt = System.currentTimeMillis();

    /**
     * 撤销编辑或删除前的连接。
     *
     * @param event 变更的设备
     */
    @EventListener
    public void changed(DeviceConnectionChanged event) {
        Connection connection = active.get(event.id());
        if (connection != null) connection.end("REVOKED");
    }

    /**
     * 在撤权事务中立即断开该成员的连接，并记录结束原因。
     *
     * @param event 成员终端权限撤销事件
     */
    @EventListener
    public void revoked(MemberTerminalRevoked event) {
        Connection connection = active.get(event.deviceId());
        if (connection != null &&
            event.username().equals(connection.entry.getActor())) {
            connection.end("REVOKED");
        }
    }

    /** 浏览器异常关闭、管理员撤权和空闲超时均由服务端处理。 */
    @Scheduled(fixedDelay = 5000)
    public void expire() {
        for (Connection connection : active.values()) {
            try {
                connection.requireAccess();
            } catch (RuntimeException failure) {
                connection.end("REVOKED");
            }
        }
    }

    /** 应用停止时关闭所有 SSH 连接。 */
    @PreDestroy
    public void stop() {
        active.values().forEach(connection -> connection.end("INTERRUPTED"));
    }

    private void finish(TerminalAuditDo entry, String result) {
        entry.setEndedAt(System.currentTimeMillis());
        entry.setOutcome(result);
        audit.updateById(entry);
    }

    /** 会话仅保存标识，避免已关闭的 SSH 通道和设备密文滞留在浏览器会话中。 */
    private final class SessionBinding implements HttpSessionBindingListener {

        private final String deviceId;
        private final String id;

        private SessionBinding(String deviceId, String id) {
            this.deviceId = deviceId;
            this.id = id;
        }

        @Override
        public void valueUnbound(HttpSessionBindingEvent event) {
            Connection connection = active.get(deviceId);
            if (connection != null && connection.id.equals(id)) connection.end("LOGOUT");
        }
    }

    private final class Connection {

        private final String id = UUID.randomUUID().toString();
        private final TerminalAuditDo entry;
        private final String sessionId;
        private final DeviceDo target;
        private volatile long lastInput = System.currentTimeMillis();
        private volatile long lastRead = lastInput;
        private volatile Session remote;
        private volatile ChannelShell channel;
        private InputStream output;
        private OutputStream input;
        private int cols = 80;
        private int rows = 24;
        private final AtomicBoolean ended = new AtomicBoolean();

        private Connection(DeviceDo target,
            TerminalAuditDo entry,
            String sessionId) {
            this.entry = entry;
            this.target = target;
            this.sessionId = sessionId;
        }

        private void start() throws JSchException, IOException {
            if (ended.get()) throw new TerminalException(TerminalErrorCode.CLOSED);
            remote = ssh.openTrustedSession(target);
            if (ended.get()) {
                remote.disconnect();
                throw new TerminalException(TerminalErrorCode.CLOSED);
            }
            requireAccess();
            channel = (ChannelShell) remote.openChannel("shell");
            channel.setPtyType("xterm-256color", cols, rows, 0, 0);
            output = channel.getInputStream();
            input = channel.getOutputStream();
            channel.connect(target.getTimeoutSeconds() * 1000);
            lastRead = System.currentTimeMillis();
        }

        private void requireAccess() {
            long now = System.currentTimeMillis();
            if (ended.get()) throw new TerminalException(TerminalErrorCode.CLOSED);
            if (now - lastInput >= IDLE_MS ||
                now - lastRead >= HEARTBEAT_MS ||
                now - entry.getStartedAt() >= MAX_LIFETIME_MS) {
                end("EXPIRED");
                throw new TerminalException(TerminalErrorCode.CLOSED);
            }
            DeviceDo current = devices.selectById(target.getId());
            if (current == null ||
                !current.isEnabled() ||
                (!administrator(entry.getActor()) &&
                    !members.terminal(entry.getActor(), target.getId())) ||
                !Objects.equals(current.getUsername(), target.getUsername()) ||
                !Objects.equals(current.getEnvironment(),
                    target.getEnvironment()) ||
                !Objects.equals(current.getHost(), target.getHost()) ||
                !Objects.equals(current.getFallbackHost(),
                    target.getFallbackHost()) ||
                current.getPort() != target.getPort() ||
                !Objects.equals(current.getCiphertext(),
                    target.getCiphertext()) ||
                !Objects.equals(current.getFingerprint(),
                    target.getFingerprint())) {
                end("REVOKED");
                throw new TerminalException(TerminalErrorCode.CLOSED);
            }
        }

        private synchronized TerminalDto transfer(int width,
            int height,
            String data) throws IOException {
            requireAccess();
            if (ended.get() || channel == null) throw new TerminalException(TerminalErrorCode.CLOSED);
            lastRead = System.currentTimeMillis();
            if (!channel.isClosed()) {
                if (cols != width || rows != height) {
                    cols = width;
                    rows = height;
                    channel.setPtySize(cols, rows, 0, 0);
                }
                if (!data.isEmpty()) {
                    lastInput = lastRead;
                    input.write(data.getBytes(StandardCharsets.UTF_8));
                    input.flush();
                }
            }
            byte[] bytes = output.readNBytes(Math.min(output.available(), 65536));
            if (ended.get()) throw new TerminalException(TerminalErrorCode.CLOSED);
            boolean closed = channel.isClosed() && output.available() == 0;
            if (closed) end("EXITED");
            return new TerminalDto(id, remote.getHost(), bytes, closed);
        }

        // 阻塞中的 SSH 写入不能阻止撤权、登出或其他设备的巡检。
        private void end(String reason) {
            if (!ended.compareAndSet(false, true)) return;
            active.remove(target.getId(), this);
            try {
                if (remote != null) remote.disconnect();
            } finally {
                finish(entry, reason);
            }
        }
    }
}
