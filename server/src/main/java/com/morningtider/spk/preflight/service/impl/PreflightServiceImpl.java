package com.morningtider.spk.preflight.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.build.dto.BuildUpgradePolicyDto;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.exception.DeviceErrorCode;
import com.morningtider.spk.device.exception.DeviceException;
import com.morningtider.spk.device.service.DeviceAgentService;
import com.morningtider.spk.device.service.DeviceService;
import com.morningtider.spk.preflight.dto.PreflightDto;
import com.morningtider.spk.preflight.dto.PreflightDto.Check;
import com.morningtider.spk.preflight.dto.PreflightDto.Verdict;
import com.morningtider.spk.preflight.entity.PreflightPolicyDo;
import com.morningtider.spk.preflight.mapper.PreflightMapper;
import com.morningtider.spk.preflight.service.PreflightService;
import com.morningtider.spk.repository.component.DsmArtifactIndex;
import com.morningtider.spk.repository.service.DsmRepositoryService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 按原始组包修订和真实文件检查。在 SSH 采集结束后才开启写入事务。 */
@Service
public class PreflightServiceImpl implements PreflightService {

    @Resource
    private DeviceService devices;

    @Resource
    private DeviceAgentService agents;

    @Resource
    private PackageStore store;

    @Resource
    private DsmArtifactIndex index;

    @Resource
    private DsmRepositoryService repository;

    @Resource
    private PreflightMapper mapper;

    @Resource
    private ObjectMapper json;

    @Resource
    private TransactionTemplate transaction;

    @Override
    public List<SpkArtifactDto> candidates(String deviceId) {
        DeviceSnapshotDto snapshot = devices.get(deviceId).snapshot();
        if (snapshot == null) return List.of();
        DsmTarget target = DsmTarget.device(snapshot.model(),
            snapshot.architecture());
        if (target == null ||
            snapshot.dsmVersion() == null ||
            snapshot.dsmVersion().isBlank()) throw new DeviceException(DeviceErrorCode.SNAPSHOT);
        return repository.compatiblePublished(snapshot.dsmVersion(), target);
    }

    @Override
    public PreflightDto check(String deviceId,
        String artifactId,
        Channel channel) {
        return evaluate(deviceId, artifactId, channel, paths -> Map.of());
    }

    @Override
    public PreflightDto agentAcceptance(String deviceId,
        String artifactId,
        Function<List<String>, Map<String, String>> probe) {
        return evaluate(deviceId, artifactId, Channel.AGENT, probe);
    }

    private PreflightDto evaluate(String deviceId,
        String artifactId,
        Channel channel,
        Function<List<String>, Map<String, String>> probe) {
        DeviceDto before = devices.get(deviceId);
        if (!before.enabled()) throw new DeviceException(DeviceErrorCode.DISABLED);
        SpkArtifactDto artifact = store.find(artifactId, false);
        Path file = store.verifyFile(artifactId).file();
        Map<String, String> info;
        String dependencies;
        try {
            info = SpkInspector.inspect(file);
            dependencies = SpkInspector.inspectDsmConfiguration(file).dependencies();
        } catch (IOException ex) {
            throw new ArtifactException(ArtifactErrorCode.SPK_REVIEW_FILE_INVALID,
                ex);
        }
        PreflightPolicyDo original = mapper.originalPolicy(artifactId);
        String revision = original == null ? null : original.getRevisionId();
        BuildUpgradePolicyDto policy =
            original == null || original.getPaths() == null
                ? null
                : BuildUpgradePolicyDto.restore(original.getPaths(),
                      original.getHealthPort(),
                      original.getHealthPath(),
                      original.getRulesJson());
        boolean viaAgent = channel == Channel.AGENT;
        DeviceDto device = viaAgent
            ? agents.sync(deviceId)
            : devices.sync(deviceId);
        boolean known =
            original != null &&
            (!"BUILD".equals(original.getKind()) || revision != null);
        List<Check> requirements = new ArrayList<>();
        if ("ONLINE".equals(device.status()) && device.snapshot() != null) {
            requirements.add(new Check("采集通道",
                    channel.name(),
                    viaAgent
                        ? "Agent 最近一次上报，未连接 SSH"
                        : "SSH 即时采集",
                    Verdict.PASS));
            if (revision != null) {
                for (String input : mapper.buildInputs(revision)) {
                    requirements.add(new Check("构建依赖",
                            "仅在构建时使用",
                            input,
                            Verdict.PASS));
                }
            }
            requirements.addAll(new DependencyTree(store, index, device.snapshot()).inspect(info,
                    dependencies));
        }
        PreflightDto report = new PreflightChecks(artifact,
            info,
            device,
            policy).evaluate(revision, known, requirements, paths ->
            viaAgent
                ? probe.apply(paths)
                : devices.checkPaths(deviceId, artifact.getPackageId(), paths));
        String content;
        try {
            content = json.writeValueAsString(report);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("无法生成预检报告", ex);
        }
        transaction.executeWithoutResult(status -> {
            if (mapper.save(deviceId, device.revision(), content) != 1) throw new DeviceException(DeviceErrorCode.CHANGED);
            mapper.prune(deviceId);
        });
        return report;
    }

    @Override
    public List<PreflightDto> recent(String deviceId) {
        devices.get(deviceId);
        return mapper.recent(deviceId).stream().map(this::parse).toList();
    }

    private PreflightDto parse(String content) {
        try {
            return json.readValue(content, PreflightDto.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("无法读取预检报告", ex);
        }
    }
}
