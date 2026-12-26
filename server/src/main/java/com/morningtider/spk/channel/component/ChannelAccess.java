package com.morningtider.spk.channel.component;

import com.morningtider.spk.artifact.component.SpkAcceptanceRelease;
import com.morningtider.spk.artifact.component.SpkUpgradeRelease;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.channel.entity.ReleaseSubscriptionDo;
import com.morningtider.spk.channel.exception.ChannelErrorCode;
import com.morningtider.spk.channel.exception.ChannelException;
import com.morningtider.spk.channel.mapper.ReleaseChannelMapper;
import com.morningtider.spk.device.dto.DeviceAgentRevoked;
import com.morningtider.spk.device.dto.DeviceConnectionChanged;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.repository.service.DsmRepositoryService;
import com.morningtider.spk.repository.vo.DsmRepositoryVo;
import com.morningtider.spk.upstream.component.WorkflowMatrix;
import com.morningtider.spk.upstream.exception.UpstreamException;
import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 渠道签发、回退与每次下载共用同一套资格规则。
 */
@Component
public class ChannelAccess {

    private static final SecureRandom RANDOM = new SecureRandom();

    @Resource
    private WorkflowMatrix matrix;

    @Resource
    private SpkAcceptanceRelease acceptanceRelease;

    @Resource
    private SpkUpgradeRelease upgrades;

    @Value("${platform.storage}")
    private Path storage;

    @Resource
    private ReleaseChannelMapper subscriptions;

    @Resource
    private PackageStore packages;

    @Resource
    private SpkSourceService sources;

    @Resource
    private DsmRepositoryService repository;

    @Value("${platform.repository-base-url}")
    private String baseUrl;

    /**
     * 已采用的 Agent 快照被清空时撤销旧令牌，防止其他设备重新绑定后复用。
     *
     * @param change 已解绑的设备
     */
    @EventListener
    public void onAgentRevoked(DeviceAgentRevoked change) {
        subscriptions.revokeDisconnected(change.id());
    }

    /**
     * 设备连接、启用状态或所属组变更时同步撤销失效订阅。
     *
     * @param change 设备变更
     */
    @EventListener
    public void onChange(DeviceConnectionChanged change) {
        subscriptions.revokeDisconnected(change.id());
    }

    /**
     * 拒绝未同步、停用或临时离线的设备。
     *
     * @param device 目标设备
     * @return 可用于目录兼容性匹配的快照
     */
    public DeviceSnapshotDto requireOnline(DeviceDto device) {
        DeviceSnapshotDto target = device.snapshot();
        if (!Boolean.TRUE.equals(device.enabled()) ||
            !"ONLINE".equals(device.status()) ||
            device.lastSyncAt() == null ||
            target == null ||
            DsmTarget.device(target.model(), target.architecture()) == null ||
            target.dsmVersion() == null ||
            !target
                .dsmVersion()
                .matches("(?:[7-9]|[1-9][0-9]{1,2})[.][0-9]{1,3}-[0-9]{1,10}")) {
            throw new ChannelException(ChannelErrorCode.OFFLINE);
        }
        return target;
    }

    /**
     * 核实订阅仍然属于原设备和获授权的设备组。
     *
     * @param pin 当前订阅
     * @param device 设备状态
     * @return 设备快照
     */
    public DeviceSnapshotDto requireDevice(ReleaseSubscriptionDo pin,
        DeviceDto device) {
        DeviceSnapshotDto snapshot = requireOnline(device);
        if (!device.id().equals(pin.getDeviceId()) ||
            !snapshot.model().equals(pin.getModel()) ||
            !snapshot.architecture().equals(pin.getArchitecture()) ||
            (pin.getBoundGroup() != null &&
                !pin.getBoundGroup().equals(device.groupName()))) {
            throw new ChannelException(ChannelErrorCode.DENIED);
        }
        return snapshot;
    }

    /**
     * 对原始文件重新计算摘要，核对当前来源规则和发布状态。
     *
     * @param id 目标制品
     * @return 通过摘要和来源校验的制品
     */
    public Verified verify(String id) {
        SpkArtifactDto item = packages.find(id, false);
        if (item.isPublicReleaseBlocked()) throw new ChannelException(ChannelErrorCode.PRIVATE);
        if (!"APPROVED".equals(item.getState()) &&
            !"PUBLISHED".equals(item.getState())) {
            throw new ChannelException(ChannelErrorCode.INELIGIBLE);
        }
        try {
            for (String member : matrix.channel(id)) {
                SpkArtifactDto candidate = member.equals(id)
                    ? item
                    : packages.find(member, false);
                if (candidate.isPublicReleaseBlocked()) throw new ChannelException(ChannelErrorCode.PRIVATE);
                sources.requireAllowed(candidate, null);
                acceptanceRelease.requireChannel(candidate);
                // 已公开的历史包继续正常供源。仅审批、尚未发布的包须通过本次渠道放行校验。
                if ("APPROVED".equals(item.getState()) &&
                    "APPROVED".equals(candidate.getState())) {
                    SpkUpgradeRelease.Check check = upgrades.require(candidate,
                        storage);
                    upgrades.recheck(candidate, storage, check);
                }
            }
        } catch (UpstreamException invalid) {
            throw new ChannelException(ChannelErrorCode.INELIGIBLE);
        }
        return new Verified(item, packages.verificationFile(id));
    }

    /**
     * 返回精确指定制品的目录，复用公开源的机型、架构和版本规则。
     *
     * @param pin 固定的订阅
     * @param file 校验通过的文件
     * @param snapshot 目标设备
     * @param address 令牌目录前缀
     * @param language DSM 界面语言
     * @return 仅包含该订阅版本的目录
     */
    public DsmRepositoryVo catalog(ReleaseSubscriptionDo pin,
        Verified file,
        DeviceSnapshotDto snapshot,
        String address,
        String language) {
        SpkArtifactDto item = file.item();
        if (!item.getId().equals(pin.getArtifactId()) ||
            !item.getPackageId().equals(pin.getPackageId()) ||
            !item.getSha256().equals(pin.getSha256())) throw new ChannelException(ChannelErrorCode.MISMATCH);
        if ("STABLE".equals(pin.getChannel()) &&
            !"PUBLISHED".equals(item.getState())) {
            throw new ChannelException(ChannelErrorCode.INELIGIBLE);
        }
        DsmRepositoryVo result = repository.acceptanceCatalog(item,
            file.path(),
            snapshot.dsmVersion(),
            address,
            language,
            DsmTarget.device(snapshot.model(), snapshot.architecture()));
        if (result.packages().isEmpty()) throw new ChannelException(ChannelErrorCode.INCOMPATIBLE);
        return result;
    }

    /**
     * 生成私有订阅入口。目录、下载与图标均使用同一受控入口。
     *
     * @param token 随机令牌，预览时不使用真实凭据
     * @return 完整地址
     */
    public String address(String token) {
        if (baseUrl.isBlank()) throw new ChannelException(ChannelErrorCode.NOT_READY);
        return (baseUrl.replaceFirst("/+$", "") +
            "/api/public/channels/" +
            token +
            "/");
    }

    /**
     * 生成只展示一次的订阅口令。
     *
     * @return 256 位随机令牌
     */
    public String token() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    /**
     * 计算令牌或预览上下文的 SHA-256。
     *
     * @param data 待计算的数据
     * @return 十六进制摘要
     */
    public String digest(String data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new ChannelException(ChannelErrorCode.UNSERIALIZABLE, e);
        }
    }

    /** 一次操作内已经核实的原始文件。 */
    public record Verified(SpkArtifactDto item, Path path) {}
}
