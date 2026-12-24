package com.morningtider.spk.device.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.device.component.AgentCredential;
import com.morningtider.spk.device.component.DsmInventory;
import com.morningtider.spk.device.dto.DeviceAgentPairDto;
import com.morningtider.spk.device.dto.DeviceAgentRevoked;
import com.morningtider.spk.device.dto.DeviceAgentStatusDto;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.entity.DeviceAgentDo;
import com.morningtider.spk.device.exception.DeviceErrorCode;
import com.morningtider.spk.device.exception.DeviceException;
import com.morningtider.spk.device.mapper.DeviceAgentMapper;
import com.morningtider.spk.device.service.DeviceAgentService;
import com.morningtider.spk.device.service.DeviceService;
import jakarta.annotation.Resource;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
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

    @Override
    public DeviceAgentPairDto issue(String id) {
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
        int changed = records.adopt(id, now - FRESH, now);
        DeviceDto device = devices.get(id);
        if (!device.enabled()) throw new DeviceException(DeviceErrorCode.DISABLED);
        if (changed == 1) return device;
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
        if (inventory != null) {
            if (capturedAt < now - FRESH ||
                capturedAt > now + 30000L ||
                !capabilities.contains("inventory-v1")) {
                throw new DeviceException(DeviceErrorCode.AGENT_REPORT);
            }
            DeviceSnapshotDto snapshot;
            try {
                snapshot = DsmInventory.parse(inventory);
                row.setSnapshotJson(json.writeValueAsString(snapshot));
            } catch (DeviceException | JsonProcessingException e) {
                throw new DeviceException(DeviceErrorCode.AGENT_REPORT, e);
            }
            DeviceSnapshotDto current = devices.get(id).snapshot();
            if (current != null && !current.model().equals(snapshot.model())) throw new DeviceException(DeviceErrorCode.AGENT_IDENTITY);
            row.setSnapshotAt(Math.min(capturedAt, now));
        }
        if (records.report(row) != 1) throw new DeviceException(DeviceErrorCode.AGENT_STALE);
    }

    private static void checkDigest(String value) {
        if (value == null || !value.matches("[0-9a-f]{64}")) throw new DeviceException(DeviceErrorCode.AGENT_REPORT);
    }

    private static boolean fresh(Long value, long now) {
        return value != null && value >= now - FRESH && value <= now;
    }
}
