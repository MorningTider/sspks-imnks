package com.morningtider.spk.acceptance.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.acceptance.exception.AcceptanceErrorCode;
import com.morningtider.spk.acceptance.exception.AcceptanceException;
import com.morningtider.spk.device.component.DsmInventory;
import com.morningtider.spk.device.entity.DeviceAgentDo;
import com.morningtider.spk.device.entity.DeviceDo;
import com.morningtider.spk.device.mapper.DeviceAgentMapper;
import com.morningtider.spk.device.mapper.DeviceMapper;
import jakarta.annotation.Resource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 仅在已授权任务存活期间接收测试 Agent 的主动请求。断线、换密或服务重启都不能续用旧许可。
 */
@Component
public class AgentBridge {

    @Value("${SPK_ACCEPTANCE_AGENT_DEVICES:}")
    private String enabled;

    @Resource
    private DeviceAgentMapper records;

    @Resource
    private DeviceMapper devices;

    @Resource
    private ObjectMapper json;

    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    /**
     * Agent 主动领取或提交一段固定验收协议。首个请求的票据为空。
     */
    public record Step(String ticket, int sequence, String lines) {}

    private record Offer(String ticket,
        String action,
        String packageId,
        List<String> paths) {}

    private record Frame(byte[] lines,
        OutputStream stream,
        CompletableFuture<Boolean> done) {}

    /**
     * 是否已由部署管理员显式指定使用 Agent。不会自动切换 SSH。
     *
     * @param id 设备编号
     * @return 是否仅经 Agent 验收
     */
    public boolean selected(String id) {
        return (id != null &&
            !id.isBlank() &&
            Arrays.stream(enabled.split(","))
                .map(String::trim)
                .anyMatch(id::equals));
    }

    /**
     * 取得已配对测试设备的身份摘要，仅供任务绑定，禁止回传。
     *
     * @param row 设备配置
     * @return 轮换时失效的摘要
     */
    public String binding(DeviceDo row) {
        if (row == null ||
            !selected(row.getId()) ||
            !row.isEnabled() ||
            !"TEST".equals(row.getEnvironment())) throw new AcceptanceException(AcceptanceErrorCode.DEVICE);
        DeviceAgentDo agent = records.selectById(row.getId());
        if (agent == null || agent.getTokenDigest() == null) throw new AcceptanceException(AcceptanceErrorCode.DEVICE);
        return agent.getTokenDigest();
    }

    /**
     * 仅由同一测试机接收当次任务，按序回传每一轮固定检查结果。
     *
     * @param id 设备标识
     * @param proof 已验证的令牌摘要
     * @param step 回传段
     * @param output 仅流式传输协议或已核准的 SPK
     * @throws IOException 协议中断
     */
    public void accept(String id,
        String proof,
        Step step,
        OutputStream output) throws IOException {
        if (!proof.equals(binding(devices.selectById(id)))) throw new AcceptanceException(AcceptanceErrorCode.DENIED);
        Session session = sessions.get(id);
        if (step.ticket() == null &&
            step.sequence() == 0 &&
            step.lines() == null) {
            if (session != null &&
                proof.equals(session.proof) &&
                session.taken.compareAndSet(false, true)) output.write(json.writeValueAsBytes(session.offer));
            return;
        }
        if (session == null ||
            !session.taken.get() ||
            !session.proof.equals(proof) ||
            !session.offer.ticket().equals(step.ticket()) ||
            step.lines() == null ||
            !step.lines().matches("[ -~\\n]{1,4096}") ||
            !step.lines().endsWith("\n") ||
            step.sequence() < 1 ||
            step.sequence() > 33 ||
            !session.sequence.compareAndSet(step.sequence(), 0)) throw new AcceptanceException(AcceptanceErrorCode.STALE);
        Frame frame = new Frame(step.lines().getBytes(StandardCharsets.US_ASCII),
            output,
            new CompletableFuture<>());
        try {
            // 最后一帧可能被立即消费并关闭会话。入队和关闭互斥，确认结果以该帧的完成信号为准。
            synchronized (session) {
                if (sessions.get(id) != session || !session.queue.offer(frame)) throw new IOException();
            }
            if (!frame.done.get(session.remaining(), TimeUnit.NANOSECONDS)) throw new IOException();
            session.sequence.set(step.sequence() + 1);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IOException(e);
        }
    }

    /**
     * 要求重新上报清单，并等待已采集的清单写入完成。
     *
     * @param row 目标测试设备
     */
    public void refresh(DeviceDo row) {
        if (!"REPORTED\n".equals(query(row, "INVENTORY", null, List.of()))) throw new AcceptanceException(AcceptanceErrorCode.STALE);
    }

    /**
     * 只读检查原修订的持久化路径，传输独立参数，拒绝任意命令。
     *
     * @param row 测试设备
     * @param packageId 套件标识
     * @param paths 相对路径
     * @return 每项路径状态
     */
    public Map<String, String> probe(DeviceDo row,
        String packageId,
        List<String> paths) {
        DsmInventory.pathRequest(packageId, paths);
        return DsmInventory.parsePaths(paths,
            query(row, "PATHS", packageId, paths));
    }

    private String query(DeviceDo row,
        String action,
        String packageId,
        List<String> paths) {
        try (Session session = open(row,
                action,
                packageId,
                paths,
                System.nanoTime() + TimeUnit.SECONDS.toNanos(120))) {
            Frame frame = session.next();
            frame.done.complete(true);
            return new String(frame.lines, StandardCharsets.US_ASCII);
        } catch (IOException e) {
            throw new AcceptanceException(AcceptanceErrorCode.STALE, e);
        }
    }

    void execute(DeviceDo row,
        NasProtocol protocol,
        long deadline) throws IOException {
        try (Session session = open(row, "EXECUTE", null, List.of(), deadline)) {
            protocol.exchange(session, session.output);
            session.finish();
        }
    }

    private Session open(DeviceDo row,
        String action,
        String packageId,
        List<String> paths,
        long deadline) throws IOException {
        Session session = new Session(row.getId(),
            binding(row),
            new Offer(UUID.randomUUID().toString(), action, packageId, paths),
            deadline);
        if (sessions.putIfAbsent(row.getId(), session) != null) throw new IOException();
        return session;
    }

    // 读到当前批次末尾才结束 HTTP 响应。每个许可都必须收到新的已认证请求。
    private final class Session extends InputStream {

        private final String id;
        private final String proof;
        private final Offer offer;
        private final long deadline;
        private final AtomicInteger sequence = new AtomicInteger(1);
        private final AtomicBoolean taken = new AtomicBoolean();
        private final ArrayBlockingQueue<Frame> queue =
            new ArrayBlockingQueue<>(1);
        private Frame current;
        private ByteArrayInputStream lines;
        private final OutputStream output = new OutputStream() {
            @Override
            public void write(int value) throws IOException {
                stream().write(value);
            }

            @Override
            public void write(byte[] bytes,
                int start,
                int length) throws IOException {
                stream().write(bytes, start, length);
            }

            private OutputStream stream() throws IOException {
                if (current == null ||
                    lines.available() != 0 ||
                    remaining() <= 0) throw new IOException();
                return current.stream;
            }
        };

        Session(String id, String proof, Offer offer, long deadline) {
            this.id = id;
            this.proof = proof;
            this.offer = offer;
            this.deadline = deadline;
        }

        long remaining() {
            return Math.max(0, deadline - System.nanoTime());
        }

        Frame next() throws IOException {
            try {
                long wait =
                    sequence.get() == 1
                        ? Math.min(remaining(), TimeUnit.SECONDS.toNanos(45))
                        : remaining();
                Frame frame = queue.poll(wait, TimeUnit.NANOSECONDS);
                if (frame == null) throw new IOException();
                return frame;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
        }

        void finish() throws IOException {
            if (current != null) {
                if (lines.available() != 0) throw new IOException();
                current.done.complete(true);
                current = null;
            }
        }

        @Override
        public int read() throws IOException {
            if (current == null || lines.available() == 0) {
                finish();
                current = next();
                lines = new ByteArrayInputStream(current.lines);
            }
            return lines.read();
        }

        @Override
        public synchronized void close() {
            sessions.remove(id, this);
            if (current != null) current.done.complete(false);
            Frame pending = queue.poll();
            if (pending != null) pending.done.complete(false);
        }
    }
}
