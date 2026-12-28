package com.morningtider.spk.device.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.device.component.AgentCredential;
import com.morningtider.spk.device.component.DeviceAgentInstaller;
import com.morningtider.spk.device.component.DeviceResourceHistory.Adopted;
import com.morningtider.spk.device.component.DeviceSshAuthorization;
import com.morningtider.spk.device.component.DsmInventory;
import com.morningtider.spk.device.dto.DeviceAgentPairDto;
import com.morningtider.spk.device.dto.DeviceAgentRevoked;
import com.morningtider.spk.device.dto.DeviceAgentStatusDto;
import com.morningtider.spk.device.dto.DeviceCollectorDto;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.entity.DeviceAgentDo;
import com.morningtider.spk.device.entity.DeviceDo;
import com.morningtider.spk.device.exception.DeviceErrorCode;
import com.morningtider.spk.device.exception.DeviceException;
import com.morningtider.spk.device.mapper.DeviceAgentMapper;
import com.morningtider.spk.device.mapper.DeviceMapper;
import com.morningtider.spk.device.service.DeviceAgentService;
import com.morningtider.spk.device.service.DeviceService;
import com.morningtider.spk.terminal.dto.TerminalDto.Authorization;
import jakarta.annotation.Resource;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 配对及密钥轮换均通过单条带条件的 SQL 完成。上报与 SSH 的采集结果分开保管。
 */
@Service
public class DeviceAgentServiceImpl implements DeviceAgentService {

    private static final long FRESH = 180000L;
    private static final Set<String> CAPABILITIES = Set.of("heartbeat",
        "inventory-v1",
        "packages",
        "tcp-listeners",
        "volume-space");

    private final Set<String> configuring = ConcurrentHashMap.newKeySet();

    @Resource
    private DeviceMapper targets;

    @Resource
    private DeviceSshAuthorization sshAuthorization;

    @Resource
    private DeviceAgentInstaller installer;

    @Resource
    private DeviceAgentMapper records;

    @Resource
    private DeviceService devices;

    @Resource
    private ApplicationEventPublisher events;

    @Resource
    private ObjectMapper json;

    @Override
    public DeviceAgentStatusDto status(String id) {
        DeviceDto device = devices.get(id);
        DeviceAgentDo agent = records.selectById(id);
        if (agent == null) return new DeviceAgentStatusDto(false,
            false,
            List.of(),
            null,
            null,
            null,
            null,
            null);
        long now = System.currentTimeMillis();
        List<String> capabilities =
            agent.getCapabilities() == null
                ? List.of()
                : List.of(agent.getCapabilities().split(","));
        Long expiry = agent.getExpiresAt();
        return new DeviceAgentStatusDto(agent.getTokenDigest() != null,
            device.enabled() && fresh(agent.getLastSeenAt(), now),
            capabilities,
            agent.getLastSeenAt(),
            agent.getSnapshotAt(),
            expiry != null && expiry > now ? expiry : null,
            agent.getPairedAt(),
            agent.getRotatedAt());
    }

    private DeviceDo authorizeMaintenance(String id,
        String actor,
        Authorization authorization) {
        DeviceDo target = targets.selectById(id);
        if (!sshAuthorization.authorized(actor, target, authorization, false)) throw new DeviceException(DeviceErrorCode.SETUP_DENIED);
        return target;
    }

    private void checkRevision(String id, long revision) {
        DeviceDo current = targets.selectById(id);
        if (current == null || current.getRevision() != revision) throw new DeviceException(DeviceErrorCode.CHANGED);
    }

    @Override
    public DeviceCollectorDto collector(String id,
        String actor,
        Authorization authorization,
        boolean upgrade) {
        DeviceDo target = authorizeMaintenance(id, actor, authorization);
        long revision = target.getRevision();
        if (!configuring.add(id)) throw new DeviceException(DeviceErrorCode.SETUP_BUSY);
        try {
            DeviceAgentDo before = records.selectById(id);
            if (before == null ||
                before.getTokenDigest() == null ||
                !fresh(before.getLastSeenAt(), System.currentTimeMillis())) {
                throw new DeviceException(DeviceErrorCode.COLLECTOR_OFFLINE);
            }
            checkRevision(id, revision);
            if (!targets.availableForMaintenance(id)) throw new DeviceException(DeviceErrorCode.COLLECTOR_OCCUPIED);
            // 设备会在 SSH 调用期间通过原配对提交清单，不能持有数据库写锁。
            long started = System.currentTimeMillis();
            DeviceAgentInstaller.CollectorResult result = installer.collector(target,
                upgrade);
            checkRevision(id, revision);
            DeviceAgentDo after = records.selectById(id);
            if (after == null ||
                !Objects.equals(after.getPairedAt(), before.getPairedAt()) ||
                after.getTokenDigest() == null) {
                throw new DeviceException(DeviceErrorCode.CHANGED);
            }
            if (result.state() == DeviceCollectorDto.State.UPDATED) {
                verifyCollectorReport(before, after, started);
            }
            return new DeviceCollectorDto(result.state(),
                result.sha256(),
                after.getSnapshotAt());
        } finally {
            configuring.remove(id);
        }
    }

    private void verifyCollectorReport(DeviceAgentDo before,
        DeviceAgentDo after,
        long started) {
        if (after.getLastSeenAt() == null ||
            after.getLastSeenAt() < started ||
            !fresh(after.getSnapshotAt(), System.currentTimeMillis()) ||
            (before.getSnapshotAt() != null &&
                after.getSnapshotAt() <= before.getSnapshotAt()) ||
            after.getSnapshotJson() == null) {
            throw new DeviceException(DeviceErrorCode.COLLECTOR_UNCONFIRMED);
        }
        try {
            if (json
                    .readValue(after.getSnapshotJson(), DeviceSnapshotDto.class)
                    .resources() == null) {
                throw new DeviceException(DeviceErrorCode.COLLECTOR_UNCONFIRMED);
            }
        } catch (JsonProcessingException e) {
            throw new DeviceException(DeviceErrorCode.COLLECTOR_UNCONFIRMED, e);
        }
    }

    @Override
    public DeviceAgentStatusDto setup(String id,
        String actor,
        Authorization authorization,
        boolean repairEmpty) {
        DeviceDo target = authorizeMaintenance(id, actor, authorization);
        if (!configuring.add(id)) throw new DeviceException(DeviceErrorCode.SETUP_BUSY);
        try {
            DeviceAgentStatusDto before = status(id);
            if (before.online()) throw new DeviceException(DeviceErrorCode.SETUP_RUNNING);
            if (repairEmpty && before.paired()) throw new DeviceException(DeviceErrorCode.SETUP_DENIED);
            DeviceAgentInstaller.Source source = installer.prepare();
            checkRevision(id, target.getRevision());
            // 回调需要独立消耗配对码和写入快照，等待 SSH 时不得持有数据库事务。
            String code = before.paired() ? "" : issueCode(id).code();
            try {
                long started = System.currentTimeMillis();
                installer.install(target, source, code, repairEmpty);
                DeviceAgentStatusDto after = status(id);
                if (!after.paired() ||
                    !after.online() ||
                    after.lastSeenAt() < started ||
                    after.snapshotAt() == null ||
                    (before.snapshotAt() != null &&
                        after.snapshotAt() <= before.snapshotAt()) ||
                    (before.paired() &&
                        !Objects.equals(before.pairedAt(), after.pairedAt()))) {
                    throw new DeviceException(DeviceErrorCode.SETUP_REPORT);
                }
                return after;
            } finally {
                if (!code.isEmpty()) records.cancelIssue(id,
                    AgentCredential.digest(code));
            }
        } finally {
            configuring.remove(id);
        }
    }

    @Override
    public DeviceAgentPairDto issue(String id) {
        if (!configuring.add(id)) throw new DeviceException(DeviceErrorCode.SETUP_BUSY);
        try {
            return issueCode(id);
        } finally {
            configuring.remove(id);
        }
    }

    private DeviceAgentPairDto issueCode(String id) {
        if (!devices.get(id).enabled()) throw new DeviceException(DeviceErrorCode.DISABLED);
        String value = AgentCredential.issue();
        DeviceAgentDo row = new DeviceAgentDo();
        row.setDeviceId(id);
        row.setPairDigest(AgentCredential.digest(value));
        row.setExpiresAt(System.currentTimeMillis() + 300000L);
        if (records.issue(row) != 1) throw new DeviceException(DeviceErrorCode.AGENT_BOUND);
        return new DeviceAgentPairDto(value, row.getExpiresAt());
    }

    @Override
    @Transactional
    public void revoke(String id) {
        if (records.deleteById(id) > 0 && records.clearAdopted(id) > 0) {
            events.publishEvent(new DeviceAgentRevoked(id));
        }
    }

    @Override
    @Transactional
    public DeviceDto sync(String id) {
        long now = System.currentTimeMillis();
        int changed = records.adopt(id, now - FRESH, now, false);
        DeviceDto device = devices.get(id);
        if (!device.enabled()) throw new DeviceException(DeviceErrorCode.DISABLED);
        if (changed == 1) {
            events.publishEvent(new Adopted(device));
            return device;
        }
        DeviceAgentDo agent = records.selectById(id);
        if (agent != null &&
            fresh(agent.getSnapshotAt(), now) &&
            fresh(agent.getLastSeenAt(), now) &&
            Objects.equals(device.lastSyncAt(), agent.getSnapshotAt()) &&
            device.snapshot() != null &&
            "AGENT".equals(device.snapshot().source()) &&
            "ONLINE".equals(device.status())) return device;
        throw new DeviceException(DeviceErrorCode.AGENT_STALE);
    }

    @Override
    public void pair(String id, String proof, String next) {
        checkDigest(next);
        DeviceAgentDo row = new DeviceAgentDo();
        row.setDeviceId(id);
        row.setPairDigest(proof);
        row.setTokenDigest(next);
        row.setPairedAt(System.currentTimeMillis());
        if (records.pair(row) != 1) throw new DeviceException(DeviceErrorCode.AGENT_AUTH);
    }

    @Override
    public void rotate(String id, String proof, String next) {
        checkDigest(next);
        if (records.rotate(id, proof, next, System.currentTimeMillis()) != 1) throw new DeviceException(DeviceErrorCode.AGENT_AUTH);
    }

    @Override
    @Transactional
    public void report(String id,
        String proof,
        List<String> capabilities,
        Long capturedAt,
        String inventory) {
        long now = System.currentTimeMillis();
        if (capabilities == null ||
            capabilities.isEmpty() ||
            capabilities.size() > CAPABILITIES.size() ||
            capabilities.stream().anyMatch(Objects::isNull) ||
            !capabilities.contains("heartbeat") ||
            !CAPABILITIES.containsAll(capabilities) ||
            new HashSet<>(capabilities).size() != capabilities.size() ||
            (capturedAt == null) != (inventory == null)) throw new DeviceException(DeviceErrorCode.AGENT_REPORT);
        DeviceAgentDo row = new DeviceAgentDo();
        row.setDeviceId(id);
        row.setTokenDigest(proof);
        row.setCapabilities(String.join(",", capabilities));
        row.setLastSeenAt(now);
        DeviceSnapshotDto snapshot = null;
        if (inventory != null) {
            if (capturedAt < now - FRESH ||
                capturedAt > now + 30000L ||
                !capabilities.contains("inventory-v1")) {
                throw new DeviceException(DeviceErrorCode.AGENT_REPORT);
            }
            try {
                snapshot = DsmInventory.parse(inventory);
                row.setSnapshotJson(json.writeValueAsString(snapshot));
            } catch (DeviceException | JsonProcessingException e) {
                throw new DeviceException(DeviceErrorCode.AGENT_REPORT, e);
            }
            row.setSnapshotAt(Math.min(capturedAt, now));
        }
        // 首条语句同时核实凭证、机型和采样顺序，避免先读取旧设备状态再竞争写入。
        if (records.report(row) != 1) {
            if (snapshot != null) {
                DeviceSnapshotDto current = devices.get(id).snapshot();
                if (current != null && !current.model().equals(snapshot.model())) throw new DeviceException(DeviceErrorCode.AGENT_IDENTITY);
            }
            throw new DeviceException(DeviceErrorCode.AGENT_STALE);
        }
        if (snapshot != null) {
            long received = System.currentTimeMillis();
            if (records.adopt(id, received - FRESH, received, true) == 1) {
                events.publishEvent(new Adopted(devices.get(id)));
            }
        }
    }

    private static void checkDigest(String value) {
        if (value == null || !value.matches("[0-9a-f]{64}")) throw new DeviceException(DeviceErrorCode.AGENT_REPORT);
    }

    private static boolean fresh(Long value, long now) {
        return value != null && value >= now - FRESH && value <= now;
    }
}
