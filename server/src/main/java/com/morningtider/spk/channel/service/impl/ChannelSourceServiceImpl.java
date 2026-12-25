package com.morningtider.spk.channel.service.impl;

import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.channel.component.ChannelAccess;
import com.morningtider.spk.channel.component.ChannelAccess.Verified;
import com.morningtider.spk.channel.entity.ReleaseSubscriptionDo;
import com.morningtider.spk.channel.exception.ChannelErrorCode;
import com.morningtider.spk.channel.exception.ChannelException;
import com.morningtider.spk.channel.mapper.ReleaseChannelMapper;
import com.morningtider.spk.channel.service.ChannelSourceService;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.exception.DeviceException;
import com.morningtider.spk.device.service.DeviceService;
import com.morningtider.spk.repository.service.DsmAcceptanceSourceService.RequestTarget;
import com.morningtider.spk.repository.vo.DsmRepositoryVo;
import com.morningtider.spk.signing.exception.SigningException;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 私有订阅读路径。每次请求重新校验权限、文件、设备和当前制品状态。
 */
@Service
@Transactional(readOnly = true)
public class ChannelSourceServiceImpl implements ChannelSourceService {

    @Resource
    private ReleaseChannelMapper subscriptions;

    @Resource
    private DeviceService devices;

    @Resource
    private ChannelAccess access;

    @Override
    public DsmRepositoryVo catalog(String token,
        RequestTarget target,
        String language,
        String updateChannel,
        String certificate) {
        ReleaseSubscriptionDo pin = requirePin(token, certificate);
        if (pin.isPaused() ||
            target.unique() == null ||
            target.arch() == null ||
            target.major() == null ||
            target.minor() == null ||
            target.build() == null ||
            !List.of("stable", "beta").contains(updateChannel)) {
            return new DsmRepositoryVo(List.of());
        }
        return authorize(pin, token, target, language, true).catalog();
    }

    @Override
    public Verified download(String token,
        String artifactId,
        RequestTarget target,
        String certificate) {
        ReleaseSubscriptionDo pin = requirePin(token, certificate);
        if (pin.isPaused() || !pin.getArtifactId().equals(artifactId)) throw new ChannelException(ChannelErrorCode.DENIED);
        return authorize(pin, token, target, "", false).file();
    }

    private ReleaseSubscriptionDo requirePin(String token, String certificate) {
        if (!token.matches("[0-9a-f]{64}")) throw new ChannelException(ChannelErrorCode.DENIED);
        ReleaseSubscriptionDo pin = subscriptions.find(access.digest(token));
        if (pin == null ||
            (pin.getCertificateSha256() != null &&
                !pin.getCertificateSha256().equals(certificate))) throw new ChannelException(ChannelErrorCode.DENIED);
        return pin;
    }

    private Offer authorize(ReleaseSubscriptionDo pin,
        String token,
        RequestTarget target,
        String language,
        boolean listing) {
        try {
            DeviceSnapshotDto snapshot = access.requireDevice(pin,
                devices.get(pin.getDeviceId()));
            if (!target.accepts(snapshot.model(),
                    snapshot.architecture(),
                    snapshot.dsmVersion())) {
                if (listing) return new Offer(new DsmRepositoryVo(List.of()),
                    null);
                throw new ChannelException(ChannelErrorCode.DENIED);
            }
            Verified file = access.verify(pin.getArtifactId());
            return new Offer(access.catalog(pin,
                    file,
                    snapshot,
                    access.address(token),
                    language),
                file);
        } catch (ArtifactException
            | SigningException
            | DeviceException
            | ChannelException denied) {
            throw new ChannelException(ChannelErrorCode.DENIED);
        }
    }

    private record Offer(DsmRepositoryVo catalog, Verified file) {}
}
