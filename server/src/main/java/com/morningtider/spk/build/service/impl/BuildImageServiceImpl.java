package com.morningtider.spk.build.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.morningtider.spk.build.component.BuildAdmission;
import com.morningtider.spk.build.component.BuildAdmission.Decision;
import com.morningtider.spk.build.component.BuildImageArchiveStore;
import com.morningtider.spk.build.component.ImageMirrorRoutes;
import com.morningtider.spk.build.component.WorkerRoutePolicy;
import com.morningtider.spk.build.dto.BuildImageDto;
import com.morningtider.spk.build.entity.BuildImageDo;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildImageMapper;
import com.morningtider.spk.build.service.BuildImageService;
import com.morningtider.spk.build.support.WorkerLease;
import com.morningtider.spk.build.toolchain.ImageTagResolver;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.platform.service.ResourceFetchService;
import jakarta.annotation.Resource;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 在独立执行端下载或校验允许的固定摘要镜像。
 */
@Service
public class BuildImageServiceImpl implements BuildImageService {

    private static final String COMPONENT = "[a-z0-9]+(?:[._-]+[a-z0-9]+)*";
    private static final String HOST_LABEL = "[a-z0-9](?:[a-z0-9-]*[a-z0-9])?";
    private static final String HOST =
        "(?:localhost|" + HOST_LABEL + "(?:[.]" + HOST_LABEL + ")+)";
    private static final Pattern REFERENCE = Pattern.compile("(" +
            HOST +
            "(?::([1-9][0-9]{0,4}))?)/" +
            COMPONENT +
            "(?:/" +
            COMPONENT +
            ")*@sha256:[0-9a-f]{64}");
    private static final Set<String> FAILURES = Set.of("PULL_FAILED",
        "PULL_TIMEOUT",
        "REGISTRY_UNAVAILABLE",
        "REGISTRY_AUTH",
        "MIRROR_UNAVAILABLE",
        "WRONG_PLATFORM",
        "VERIFY_FAILED",
        "WORKER_ERROR",
        "ARCHIVE_MISSING",
        "ARCHIVE_INVALID",
        "ARCHIVE_SPACE",
        "LOAD_FAILED");

    @Resource
    private PlatformSettingsService platformSettings;

    @Resource
    private BuildAdmission admission;

    @Resource
    private TransactionTemplate transaction;

    @Resource
    private ResourceFetchService resourceFetchService;

    @Resource
    private WorkerRoutePolicy workerRoutes;

    @Resource
    private BuildImageMapper mapper;

    @Resource
    private BuildImageArchiveStore archives;

    @Resource
    private ImageTagResolver tagResolver;

    @Resource
    private ImageMirrorRoutes mirrorRoutes;

    @Override
    public Set<String> registries() {
        return mirrorRoutes.registries();
    }

    @Override
    public List<BuildImageDto> recent() {
        return mapper
            .recent(Instant.now().toEpochMilli())
            .stream()
            .map(BuildImageDto::from)
            .toList();
    }

    @Override
    public BuildImageDto enqueue(String image, String targetPlatform) {
        String reference = image == null ? "" : image.trim();
        String platform = validateTarget(targetPlatform);
        // 解析标签期间不占用队列写锁，离线 ID 和已固定的摘要不发起网络请求。
        if (!reference.contains("@") && !reference.startsWith("sha256:")) {
            reference = tagResolver.resolve(reference, platform, registries());
        }
        if (reference.length() > 512 || !allowed(reference)) {
            throw new BuildException(BuildErrorCode.BUILD_IMAGE_REFERENCE_FORBIDDEN);
        }
        return enqueueAllowed(reference, platform);
    }

    @Override
    public BuildImageDto importArchive(InputStream stream,
        long size,
        String image,
        String targetPlatform) {
        String platform = validateTarget(targetPlatform);
        archives.store(stream, size, image);
        return enqueueAllowed(image, platform);
    }

    private String validateTarget(String platform) {
        if (platform == null) return "linux/amd64";
        if (!platform.matches("linux/(amd64|arm64)")) throw new BuildException(BuildErrorCode.BUILD_TARGET_INVALID);
        return platform;
    }

    private BuildImageDto enqueueAllowed(String reference, String platform) {
        return transaction.execute(status -> {
            int changed = mapper.enqueue(UUID.randomUUID().toString(),
                reference,
                Instant.now().toEpochMilli());
            BuildImageDo task = mapper.selectOne(Wrappers.lambdaQuery(BuildImageDo.class).eq(BuildImageDo::getImage,
                    reference));
            if (changed == 1) {
                mapper.saveTarget(task.getId(), platform);
            } else if (!platform.equals(mapper.target(task.getId()))) {
                throw new BuildException(BuildErrorCode.BUILD_TARGET_INVALID);
            }
            task.setTargetPlatform(platform);
            return BuildImageDto.from(task);
        });
    }

    @Override
    public boolean hasQueued() {
        return mapper.exists(Wrappers.lambdaQuery(BuildImageDo.class).eq(BuildImageDo::getState,
                "QUEUED"));
    }

    @Override
    public int discardInvalid(boolean offlineImages,
        String targetPlatform,
        long now) {
        // 每次同步处理有限数量，避免大量已停用的历史请求长时间占用队列写锁。
        int rejected = 0;
        while (rejected < BuildAdmission.PAGE_SIZE) {
            BuildImageDo item = mapper.peek(offlineImages, targetPlatform, now);
            if (item == null || allowed(item.getImage())) break;
            String reason = archives.isImageId(item.getImage())
                ? "ARCHIVE_MISSING"
                : "REGISTRY_DISABLED";
            if (mapper.rejectQueued(item.getId(), now, reason) == 0) break;
            rejected++;
        }
        return rejected;
    }

    @Override
    @Transactional
    public BuildImageDto.Claim claim(boolean offlineImages,
        String worker,
        String targetPlatform) {
        admission.lockQueue();
        long now = Instant.now().toEpochMilli();
        mapper.expire(now);
        discardInvalid(offlineImages, targetPlatform, now);
        BuildImageDo queued = mapper.next(offlineImages, targetPlatform);
        if (queued == null) {
            return null;
        }
        Decision decision = admission.image(worker,
            platformSettings.automation(),
            now);
        if (decision == null) return null;
        String lease = WorkerLease.issue(worker);
        if (mapper.claim(queued.getId(),
                lease,
                now + Duration.ofMinutes(6).toMillis(),
                now) != 1) {
            return null;
        }
        if (!allowed(queued.getImage())) {
            mapper.finish(queued.getId(),
                lease,
                null,
                archives.isImageId(queued.getImage())
                    ? "ARCHIVE_MISSING"
                    : "REGISTRY_DISABLED",
                now);
            return null;
        }
        admission.reserve(decision, lease, queued.getId());
        // 独立预热任务不属于某个项目，与领取租约一起读取全局策略。
        return new BuildImageDto.Claim(queued.getId(),
            queued.getImage(),
            lease,
            workerRoutes.forImage(resourceFetchService.read(null, null).effective(),
                platformSettings.automation().services(),
                queued.getImage()));
    }

    @Override
    public void finish(String id, String lease, BuildImageDto.Outcome outcome) {
        String actual = outcome.actualImageId();
        String failure = outcome.failure();
        if ((actual == null &&
                (failure == null || !FAILURES.contains(failure))) ||
            (actual != null &&
                (failure != null || !actual.matches("sha256:[0-9a-f]{64}")))) {
            throw new BuildException(BuildErrorCode.BUILD_IMAGE_EVIDENCE_INVALID);
        }
        if (mapper.finish(id,
                lease,
                actual,
                failure,
                Instant.now().toEpochMilli()) == 1) {
            return;
        }
        BuildImageDo previous = mapper.selectById(id);
        String completed = actual == null ? "FAILED" : "SUCCEEDED";
        if (previous == null ||
            !Objects.equals(lease, previous.getLeaseId()) ||
            !completed.equals(previous.getState()) ||
            !Objects.equals(actual, previous.getActualImageId()) ||
            !Objects.equals(failure, previous.getFailure())) {
            throw new BuildException(BuildErrorCode.BUILD_LEASE_LOST);
        }
    }

    @Override
    public boolean allowed(String image) {
        if (archives.isImageId(image)) {
            return archives.contains(image);
        }
        Matcher match = REFERENCE.matcher(image);
        if (!match.matches() || !registries().contains(match.group(1))) {
            return false;
        }
        String port = match.group(2);
        return port == null || Integer.parseInt(port) <= 65535;
    }
}
