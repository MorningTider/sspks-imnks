package com.morningtider.spk.channel.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.component.SpkReleaseDependencies;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.channel.component.ChannelAccess;
import com.morningtider.spk.channel.component.ChannelAccess.Verified;
import com.morningtider.spk.channel.dto.ChannelPlanDto;
import com.morningtider.spk.channel.dto.ChannelPlanDto.Change;
import com.morningtider.spk.channel.dto.ChannelPlanDto.Pin;
import com.morningtider.spk.channel.dto.ChannelUpdateDto;
import com.morningtider.spk.channel.dto.ChannelUpdateDto.Action;
import com.morningtider.spk.channel.entity.ReleaseSubscriptionDo;
import com.morningtider.spk.channel.exception.ChannelErrorCode;
import com.morningtider.spk.channel.exception.ChannelException;
import com.morningtider.spk.channel.mapper.ReleaseChannelMapper;
import com.morningtider.spk.channel.service.ReleaseChannelService;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.service.DeviceService;
import com.morningtider.spk.preflight.dto.DependencyAvailabilityDto;
import com.morningtider.spk.preflight.service.DependencyAvailabilityService;
import com.morningtider.spk.signing.exception.SigningException;
import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 预览和应用共用同一套目标解析和资格检查，批次内复用已校验文件。
 */
@Service
public class ReleaseChannelServiceImpl implements ReleaseChannelService {

    @Resource
    private DependencyAvailabilityService availability;

    @Resource
    private DeviceService devices;

    @Resource
    private ReleaseChannelMapper subscriptions;

    @Resource
    private ChannelAccess access;

    @Resource
    private ObjectMapper json;

    @Override
    @Transactional(readOnly = true)
    public List<Pin> list(String packageId) {
        Map<String, DeviceDto> known = devices
            .list()
            .stream()
            .collect(Collectors.toMap(DeviceDto::id, Function.identity()));
        return subscriptions
            .list(packageId)
            .stream()
            .filter(row -> known.containsKey(row.getDeviceId()))
            .map(row -> pin(known.get(row.getDeviceId()), row))
            .toList();
    }

    @Override
    public ChannelPlanDto preview(ChannelUpdateDto input, String actor) {
        Batch batch = plan(input, actor);
        return new ChannelPlanDto(batch.fingerprint(),
            batch.allowed(),
            batch
                .rows()
                .stream()
                .map(row -> change(row, null))
                .toList());
    }

    @Override
    @Transactional
    public ChannelPlanDto apply(ChannelUpdateDto input, String actor) {
        Batch batch = plan(input, actor);
        if (!batch.fingerprint().equals(input.fingerprint())) throw new ChannelException(ChannelErrorCode.STALE);
        if (!batch.allowed()) throw new ChannelException(ChannelErrorCode.BLOCKED);
        List<Change> result = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (Decision row : batch.rows()) {
            String address = null;
            ReleaseSubscriptionDo previous = row.before();
            ReleaseSubscriptionDo target = row.after();
            int affected;
            if (target == null) {
                affected = subscriptions.revoke(previous);
            } else {
                if (previous == null || input.action() == Action.ROTATE) {
                    String token = access.token();
                    target.setTokenHash(access.digest(token));
                    address = access.address(token);
                }
                target.setRevision(UUID.randomUUID().toString());
                target.setActor(actor);
                target.setUpdatedAt(now);
                affected = subscriptions.save(target,
                    previous == null ? null : previous.getRevision());
            }
            if (affected != 1) throw new ChannelException(ChannelErrorCode.STALE);
            result.add(change(row, address));
        }
        return new ChannelPlanDto(batch.fingerprint(), true, result);
    }

    private Batch plan(ChannelUpdateDto input, String actor) {
        if (input.action() == null ||
            (input.action() == Action.ASSIGN &&
                (input.artifactId() == null ||
                    input.channel() == null ||
                    !Set.of("DEVELOPMENT", "TEST", "STABLE").contains(input.channel())))) {
            throw new ChannelException(ChannelErrorCode.INVALID);
        }
        Set<String> ids = new HashSet<>(input.deviceIds());
        Set<String> groups = new HashSet<>(input.groupNames());
        if (groups.stream().anyMatch(String::isBlank) ||
            (ids.isEmpty() && groups.isEmpty())) {
            throw new ChannelException(ChannelErrorCode.INVALID);
        }
        List<DeviceDto> targets = devices
            .list()
            .stream()
            .filter(device ->
                    ids.contains(device.id()) ||
                    groups.contains(device.groupName()))
            .sorted(Comparator.comparing(DeviceDto::id))
            .toList();
        if (!targets
                .stream()
                .map(DeviceDto::id)
                .collect(Collectors.toSet())
                .containsAll(ids) ||
            !targets
                .stream()
                .map(DeviceDto::groupName)
                .collect(Collectors.toSet())
                .containsAll(groups)) {
            throw new ChannelException(ChannelErrorCode.STALE);
        }
        Map<String, ReleaseSubscriptionDo> old = subscriptions
            .list(input.packageId())
            .stream()
            .collect(Collectors.toMap(ReleaseSubscriptionDo::getDeviceId,
                    Function.identity()));
        Map<String, Verified> files = new HashMap<>();
        List<Decision> rows = new ArrayList<>();
        List<Evidence> evidence = new ArrayList<>();
        for (DeviceDto device : targets) {
            ReleaseSubscriptionDo before = old.get(device.id());
            boolean direct = ids.contains(device.id());
            if (before == null && input.action() != Action.ASSIGN && !direct) continue;
            Decision decision = decide(input, device, before, direct, files);
            rows.add(decision);
            DeviceSnapshotDto snapshot = device.snapshot();
            ReleaseSubscriptionDo after = decision.after();
            evidence.add(new Evidence(device.id(),
                    device.name(),
                    device.groupName(),
                    device.environment(),
                    device.host(),
                    device.port(),
                    device.fallbackHost(),
                    device.fingerprint(),
                    direct,
                    snapshot == null ? null : snapshot.dsmVersion(),
                    before == null ? null : before.getRevision(),
                    after,
                    decision.problem()));
        }
        if (rows.isEmpty()) throw new ChannelException(ChannelErrorCode.INVALID);
        try {
            String digest = access.digest(json.writeValueAsString(List.of(actor, input.packageId(), input.action(), evidence)));
            return new Batch(digest,
                rows.stream().allMatch(row -> row.problem() == null),
                rows);
        } catch (JsonProcessingException e) {
            throw new ChannelException(ChannelErrorCode.UNSERIALIZABLE, e);
        }
    }

    private Decision decide(ChannelUpdateDto input,
        DeviceDto device,
        ReleaseSubscriptionDo before,
        boolean direct,
        Map<String, Verified> files) {
        if (before == null && input.action() != Action.ASSIGN) {
            return new Decision(device, null, null, "该设备尚未订阅此套件");
        }
        if (input.action() == Action.REVOKE) return new Decision(device,
            before,
            null,
            null);
        ReleaseSubscriptionDo next = new ReleaseSubscriptionDo();
        if (before != null) BeanUtils.copyProperties(before, next);
        if (input.action() == Action.PAUSE) {
            next.setPaused(true);
            return new Decision(device, before, next, null);
        }
        try {
            DeviceSnapshotDto snapshot =
                before == null
                    ? access.requireOnline(device)
                    : access.requireDevice(before, device);
            if (input.action() == Action.ASSIGN) {
                next.setDeviceId(device.id());
                next.setPackageId(input.packageId());
                next.setModel(snapshot.model());
                next.setArchitecture(snapshot.architecture());
                next.setBoundGroup(direct ? null : device.groupName());
                if (before != null &&
                    (!before.getArtifactId().equals(input.artifactId()) ||
                        !before.getChannel().equals(input.channel()))) {
                    next.setPreviousId(before.getArtifactId());
                    next.setPreviousSha256(before.getSha256());
                    next.setPreviousVersion(before.getVersion());
                    next.setPreviousChannel(before.getChannel());
                }
                next.setChannel(input.channel());
                next.setArtifactId(input.artifactId());
            } else if (input.action() == Action.ROLLBACK) {
                if (before.getPreviousId() == null) return new Decision(device,
                    before,
                    before,
                    "没有可回退的上一份订阅");
                next.setChannel(before.getPreviousChannel());
                next.setArtifactId(before.getPreviousId());
                next.setSha256(before.getPreviousSha256());
                next.setPreviousId(null);
                next.setPreviousChannel(null);
                next.setPreviousSha256(null);
                next.setPreviousVersion(null);
            }
            if (input.action() != Action.ROTATE) next.setPaused(false);
            Verified file = files.computeIfAbsent(next.getArtifactId(),
                access::verify);
            if (input.action() == Action.ASSIGN) {
                if (before != null &&
                    Objects.equals(before.getArtifactId(),
                        next.getArtifactId()) &&
                    !before.getSha256().equals(file.item().getSha256())) throw new ChannelException(ChannelErrorCode.MISMATCH);
                next.setSha256(file.item().getSha256());
            }
            next.setVersion(file.item().getVersion());
            access.catalog(next, file, snapshot, access.address("preview"), "");
            if (input.action() != Action.ROTATE) {
                DependencyAvailabilityDto report = availability.inspect(device.id(),
                    next.getArtifactId());
                if (!report.canPublish()) return new Decision(device,
                    before,
                    before,
                    SpkReleaseDependencies.describe(report));
            }
            return new Decision(device, before, next, null);
        } catch (ChannelException
            | ArtifactException
            | SigningException blocked) {
            return new Decision(device, before, before, blocked.getMessage());
        }
    }

    private Change change(Decision row, String address) {
        DeviceDto device = row.device();
        return new Change(device.id(),
            device.name(),
            device.groupName(),
            pin(device, row.before()),
            pin(device, row.after()),
            row.problem(),
            address);
    }

    private Pin pin(DeviceDto device, ReleaseSubscriptionDo row) {
        return row == null
            ? null
            : new Pin(device.id(),
                  device.name(),
                  device.groupName(),
                  row.getChannel(),
                  row.getArtifactId(),
                  row.getVersion(),
                  row.getSha256(),
                  row.isPaused(),
                  row.getPreviousVersion(),
                  row.getUpdatedAt(),
                  Objects.toString(row.getActor(), ""));
    }

    private record Batch(String fingerprint,
        boolean allowed,
        List<Decision> rows) {}

    private record Decision(DeviceDto device,
        ReleaseSubscriptionDo before,
        ReleaseSubscriptionDo after,
        String problem) {}

    private record Evidence(String deviceId,
        String name,
        String group,
        String environment,
        String host,
        Integer port,
        String fallbackHost,
        String fingerprint,
        boolean direct,
        String firmware,
        String priorRevision,
        ReleaseSubscriptionDo target,
        String problem) {}
}
