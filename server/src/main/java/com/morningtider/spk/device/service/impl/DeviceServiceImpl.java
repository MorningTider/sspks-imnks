package com.morningtider.spk.device.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.device.component.DeviceAgentInstaller;
import com.morningtider.spk.device.component.DeviceCredentials;
import com.morningtider.spk.device.component.DeviceResourceHistory.Adopted;
import com.morningtider.spk.device.component.DeviceSshClient;
import com.morningtider.spk.device.dto.DeviceConnectionChanged;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DeviceInputDto;
import com.morningtider.spk.device.dto.DeviceInventoryDto;
import com.morningtider.spk.device.dto.DeviceProbeDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.entity.DeviceDo;
import com.morningtider.spk.device.exception.DeviceErrorCode;
import com.morningtider.spk.device.exception.DeviceException;
import com.morningtider.spk.device.mapper.DeviceMapper;
import com.morningtider.spk.device.service.DeviceService;
import jakarta.annotation.Resource;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 按设备保存凭证与身份，只在完整采集成功时替换快照。SSH 期间不占用数据库事务。
 */
@Service
public class DeviceServiceImpl implements DeviceService {

    private static final Pattern LABEL = Pattern.compile("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?");
    private final Set<String> syncing = ConcurrentHashMap.newKeySet();

    @Resource
    private DeviceMapper records;

    @Resource
    private ApplicationEventPublisher events;

    @Resource
    private DeviceCredentials credentials;

    @Resource
    private DeviceSshClient ssh;

    @Resource
    private DeviceAgentInstaller agentInstaller;

    @Resource
    private ObjectMapper json;

    @Override
    public List<DeviceDto> list() {
        return records
            .selectList(Wrappers.<DeviceDo>lambdaQuery().orderByAsc(DeviceDo::getName,
                    DeviceDo::getId))
            .stream()
            .map(this::info)
            .toList();
    }

    @Override
    public DeviceDto get(String id) {
        return info(find(id));
    }

    @Override
    @Transactional
    public DeviceDto save(String id, DeviceInputDto input) {
        DeviceDo row = id == null ? new DeviceDo() : find(id);
        Long previousSyncAt = row.getLastSyncAt();
        if (id == null) row.setId(UUID.randomUUID().toString());
        String name = trim(input.name());
        String environment = Objects.requireNonNullElse(input.environment(),
            "PRODUCTION");
        String group = trim(input.groupName());
        String host = trim(input.host());
        String fallback = trim(input.fallbackHost());
        String username = trim(input.username());
        String auth = Objects.requireNonNullElse(input.authType(), "PASSWORD");
        int port = Objects.requireNonNullElse(input.port(), 22);
        int timeout = Objects.requireNonNullElse(input.timeoutSeconds(), 20);
        int sync = Objects.requireNonNullElse(input.syncMinutes(), 0);
        if (name.isEmpty() ||
            name.length() > 100 ||
            group.length() > 100 ||
            !Set.of("PRODUCTION", "TEST").contains(environment) ||
            !validHost(host) ||
            (!fallback.isEmpty() &&
                (!validHost(fallback) || fallback.equalsIgnoreCase(host))) ||
            port < 1 ||
            port > 65535 ||
            (!username.isEmpty() &&
                !username.matches("[a-zA-Z0-9_][a-zA-Z0-9_.@-]{0,127}")) ||
            (username.isEmpty() &&
                input.secret() != null &&
                !input.secret().isEmpty()) ||
            !Set.of("PRIVATE_KEY", "PASSWORD").contains(auth) ||
            timeout < 1 ||
            timeout > 120 ||
            sync < 0 ||
            sync > 10080) {
            throw new DeviceException(DeviceErrorCode.INVALID);
        }
        if (input.secret() != null) {
            if (input.secret().isEmpty()) {
                row.setCiphertext(null);
                row.setFingerprint(null);
                row.setSnapshotJson(null);
                row.setLastSyncAt(null);
            } else {
                row.setCiphertext(credentials.encrypt(row.getId(), auth, input.secret()));
            }
        } else if (row.getCiphertext() != null &&
            (!auth.equals(row.getAuthType()) ||
                !username.equals(row.getUsername()))) {
            throw new DeviceException(DeviceErrorCode.BAD_SECRET);
        }
        boolean enabled = !Boolean.FALSE.equals(input.enabled());
        if (input.secret() != null ||
            !host.equals(row.getHost()) ||
            !fallback.equals(row.getFallbackHost()) ||
            port != row.getPort() ||
            enabled != row.isEnabled()) {
            row.setLastAttemptAt(null);
            row.setError(null);
            row.setConnectedHost(null);
            row.setElapsedMs(null);
            clearResources(row);
        }
        row.setName(name);
        row.setEnvironment(environment);
        row.setGroupName(group);
        row.setHost(host);
        row.setFallbackHost(fallback);
        row.setPort(port);
        row.setUsername(username);
        row.setAuthType(auth);
        row.setTimeoutSeconds(timeout);
        row.setEnabled(enabled);
        row.setSyncMinutes(sync);
        if (id == null) {
            records.insert(row);
        } else {
            update(row, previousSyncAt);
            events.publishEvent(new DeviceConnectionChanged(id));
        }
        return info(row);
    }

    private void clearResources(DeviceDo row) {
        // 保留原有清单用于诊断，避免新连接首次同步失败时重新展示原设备的系统读数。
        if (row.getSnapshotJson() == null) return;
        try {
            ObjectNode previous = json.readValue(row.getSnapshotJson(),
                ObjectNode.class);
            if (previous.remove("resources") != null) {
                row.setSnapshotJson(json.writeValueAsString(previous));
            }
        } catch (JsonProcessingException e) {
            throw new DeviceException(DeviceErrorCode.SNAPSHOT, e);
        }
    }

    @Override
    public void delete(String id) {
        if (records.deleteById(id) == 0) throw new DeviceException(DeviceErrorCode.MISSING);
        events.publishEvent(new DeviceConnectionChanged(id));
    }

    @Override
    public void checkAgent(String id) {
        agentInstaller.check(trusted(id));
    }

    @Override
    public DeviceProbeDto probe(String id) {
        return ssh.probe(enabled(id));
    }

    @Override
    public DeviceDto trust(String id, String fingerprint) {
        DeviceDo row = enabled(id);
        if (fingerprint == null ||
            !fingerprint.matches("SHA256:[A-Za-z0-9+/]{43}") ||
            (row.getFingerprint() != null &&
                !row.getFingerprint().equals(fingerprint)) ||
            !fingerprint.equals(ssh.probe(row).fingerprint())) {
            throw new DeviceException(DeviceErrorCode.MISMATCH);
        }
        row.setFingerprint(fingerprint);
        update(row, row.getLastSyncAt());
        return info(row);
    }

    @Override
    public DeviceDto sync(String id) {
        return collect(id, false);
    }

    @Override
    public void syncIfDue(String id) {
        collect(id, true);
    }

    private DeviceDto collect(String id, boolean scheduled) {
        if (!syncing.add(id)) throw new DeviceException(DeviceErrorCode.BUSY);
        try {
            DeviceDo row = scheduled
                ? records.dueDevice(id, System.currentTimeMillis())
                : trusted(id);
            if (row == null) return null;
            long start = System.nanoTime();
            row.setLastAttemptAt(System.currentTimeMillis());
            try {
                DeviceInventoryDto result = ssh.inventory(row);
                row.setSnapshotJson(json.writeValueAsString(result.snapshot()));
                row.setConnectedHost(result.host());
                row.setError(null);
            } catch (DeviceException e) {
                row.setError(e.getMessage());
                row.setConnectedHost(null);
            } catch (JsonProcessingException e) {
                throw new DeviceException(DeviceErrorCode.SNAPSHOT, e);
            }
            row.setElapsedMs(Duration.ofNanos(System.nanoTime() - start).toMillis());
            DeviceDo saved = records.finishSsh(row,
                System.currentTimeMillis(),
                scheduled);
            if (saved == null && !scheduled) throw new DeviceException(DeviceErrorCode.CHANGED);
            if (saved == null) return null;
            DeviceDto device = info(saved);
            if (saved.getError() == null) events.publishEvent(new Adopted(device));
            return device;
        } finally {
            syncing.remove(id);
        }
    }

    @Override
    public Map<String, String> checkPaths(String id,
        String packageId,
        List<String> paths) {
        DeviceDo row = trusted(id);
        Map<String, String> result = ssh.checkPaths(row, packageId, paths);
        if (find(id).getRevision() != row.getRevision()) throw new DeviceException(DeviceErrorCode.CHANGED);
        return result;
    }

    private static String trim(String value) {
        return value == null ? "" : value.strip();
    }

    private static boolean validHost(String host) {
        if (host.isEmpty() || host.length() > 253 || host.contains("%")) return false;
        if (host.indexOf(':') >= 0 || host.matches("[0-9.]+")) {
            try {
                if (host.contains(":")) {
                    if (!host.matches("[A-Fa-f0-9:.]+")) return false;
                    return URI.create("ssh://[" + host + "]").getHost() != null;
                }
                String[] parts = host.split("\\.", -1);
                if (parts.length != 4) return false;
                for (String part : parts) {
                    if (!part.matches("0|[1-9][0-9]{0,2}") ||
                        Integer.parseInt(part) > 255) return false;
                }
                return true;
            } catch (IllegalArgumentException e) {
                return false;
            }
        }
        for (String label : host.split("\\.", -1)) {
            if (!LABEL.matcher(label).matches()) return false;
        }
        return true;
    }

    private DeviceDo find(String id) {
        DeviceDo row = records.selectById(id);
        if (row == null) throw new DeviceException(DeviceErrorCode.MISSING);
        return row;
    }

    private DeviceDo enabled(String id) {
        DeviceDo row = find(id);
        if (!row.isEnabled()) throw new DeviceException(DeviceErrorCode.DISABLED);
        return row;
    }

    private DeviceDo trusted(String id) {
        DeviceDo row = enabled(id);
        if (row.getFingerprint() == null) throw new DeviceException(DeviceErrorCode.UNTRUSTED);
        if (row.getCiphertext() == null) throw new DeviceException(DeviceErrorCode.NO_CREDENTIAL);
        return row;
    }

    private void update(DeviceDo row, Long previousSyncAt) {
        if (records.replaceRevision(row, previousSyncAt) != 1) throw new DeviceException(DeviceErrorCode.CHANGED);
        row.setRevision(row.getRevision() + 1);
    }

    private DeviceDto info(DeviceDo d) {
        DeviceSnapshotDto snapshot;
        try {
            snapshot =
                d.getSnapshotJson() == null
                    ? null
                    : json.readValue(d.getSnapshotJson(),
                          DeviceSnapshotDto.class);
        } catch (JsonProcessingException e) {
            throw new DeviceException(DeviceErrorCode.SNAPSHOT, e);
        }
        String status = !d.isEnabled()
            ? "DISABLED"
            : d.getLastAttemptAt() == null
              ? "NEVER"
              : d.getError() != null
                ? "OFFLINE"
                : "ONLINE";
        return new DeviceDto(d.getId(),
            d.getName(),
            d.getEnvironment(),
            d.getGroupName(),
            d.getHost(),
            d.getFallbackHost(),
            d.getPort(),
            d.getUsername(),
            d.getAuthType(),
            d.getTimeoutSeconds(),
            d.isEnabled(),
            d.getSyncMinutes(),
            d.getCiphertext() != null,
            d.getFingerprint(),
            d.getLastSyncAt(),
            d.getLastAttemptAt(),
            status,
            d.getError(),
            d.getConnectedHost(),
            d.getElapsedMs(),
            snapshot,
            d.getRevision());
    }
}
