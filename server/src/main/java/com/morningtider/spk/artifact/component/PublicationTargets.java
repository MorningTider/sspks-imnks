package com.morningtider.spk.artifact.component;

import com.morningtider.spk.artifact.dto.PublicationTargetDto;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.entity.PublicationTargetDo;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.mapper.PublicationTargetMapper;
import com.morningtider.spk.artifact.support.DsmCompatibility;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.exception.DeviceException;
import com.morningtider.spk.device.service.DeviceService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

/** 按管理员确认的设备条件核对平台已采纳的清单，不发起设备连接。 */
@Component
public class PublicationTargets {

    @Resource
    private PublicationTargetMapper mapper;

    @Resource
    private DeviceService devices;

    /** 读取自动构建的发布设备。 */
    public PublicationTargetDto build(String project) {
        return from(mapper.build(project));
    }

    /** 读取第三方自动发布的设备。 */
    public PublicationTargetDto external(String rule) {
        return from(mapper.external(rule));
    }

    /** 项目关闭发布时清理旧绑定。 */
    public void saveBuild(String project, PublicationTargetDto target) {
        if (target == null) {
            mapper.clearBuild(project);
        } else {
            mapper.saveBuild(project, row(target));
        }
    }

    /** 第三方发布规则删除时数据库级联解除绑定。 */
    public void saveExternal(String rule, PublicationTargetDto target) {
        mapper.saveExternal(rule, row(target));
    }

    /** 仅接受与当前快照一致的选择，避免旧版客户端覆盖已绑定的策略。 */
    public void requireSelection(PublicationTargetDto target,
        String firmware,
        PublicationTargetDto previous) {
        if (target == null) {
            if (firmware != null && previous != null) {
                throw new ArtifactException(ArtifactErrorCode.SPK_ACCEPTANCE_TARGET_INVALID);
            }
            return;
        }
        if (firmware == null ||
            !firmware.equals(target.firmware()) ||
            current(target) == null) {
            throw new ArtifactException(ArtifactErrorCode.SPK_RUNTIME_CHECK_STALE);
        }
    }

    /** 验收结果必须属于同一设备及同一制品，且目前仍在运行已验收版本。 */
    public boolean passed(SpkArtifactDto artifact,
        PublicationTargetDto target) {
        return "PASSED".equals(result(artifact, target));
    }

    /**
     * 按设备和制品摘要读取最新结果。失败记录始终拒绝，清单失效时通过记录视为缺失。
     *
     * @param artifact 待发布制品
     * @param target 规则指定的设备
     * @return PASSED、FAILED 或缺少有效证据时的 null
     */
    public String result(SpkArtifactDto artifact, PublicationTargetDto target) {
        String latest = mapper.latestResult(artifact.getId(),
            artifact.getSha256(),
            row(target));
        if (!"PASSED".equals(latest)) return latest;
        DeviceSnapshotDto snapshot = current(target);
        return snapshot != null &&
            snapshot.packages() != null &&
            snapshot
                .packages()
                .stream()
                .anyMatch(item ->
                        artifact.getPackageId().equals(item.packageId()) &&
                        artifact.getVersion().equals(item.version()) &&
                        "RUNNING".equals(item.status()))
            ? latest
            : null;
    }

    private DeviceSnapshotDto current(PublicationTargetDto target) {
        if (target.deviceId() == null ||
            target.deviceId().isBlank() ||
            target.machine() == null ||
            !DsmCompatibility.supportedMinimum(target.firmware())) return null;
        DeviceDto device;
        try {
            device = devices.get(target.deviceId());
        } catch (DeviceException missing) {
            return null;
        }
        if (!device.freshForAcceptance(System.currentTimeMillis())) return null;
        DeviceSnapshotDto snapshot = device.snapshot();
        return target.deviceId().equals(device.id()) &&
            target.model().equals(snapshot.model()) &&
            target.architecture().equals(snapshot.architecture()) &&
            target.firmware().equals(snapshot.dsmVersion())
            ? snapshot
            : null;
    }

    private PublicationTargetDo row(PublicationTargetDto target) {
        return new PublicationTargetDo(target.deviceId(),
            target.model(),
            target.architecture(),
            target.firmware());
    }

    private PublicationTargetDto from(PublicationTargetDo target) {
        return target == null
            ? null
            : new PublicationTargetDto(target.deviceId(),
                  target.model(),
                  target.architecture(),
                  target.firmware());
    }
}
