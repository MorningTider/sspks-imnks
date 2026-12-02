package com.morningtider.spk.build.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.build.dto.BuildClaimDto;
import com.morningtider.spk.build.dto.BuildTaskDto;
import com.morningtider.spk.build.entity.BuildTaskDo;
import com.morningtider.spk.build.mapper.BuildTaskMapper;
import com.morningtider.spk.build.service.BuildTaskService;
import com.morningtider.spk.common.component.PlatformErrorCode;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * 为已检测的候选保存可重复读取的构建输入。
 */
@Service
public class BuildTaskServiceImpl implements BuildTaskService {

    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}");
    private static final Pattern IMAGE = Pattern.compile(
        "([a-z0-9][a-z0-9./:_-]*@)?sha256:[0-9a-f]{64}"
    );

    @Resource
    private BuildTaskMapper buildTaskMapper;

    @Resource
    private PackageStore packageStore;

    @Resource
    private UpstreamProjectService upstreamProjectService;

    @Override
    public BuildTaskDto enqueue(
        String projectId,
        String commitSha,
        String image
    ) {
        if (
            projectId == null ||
            projectId.isBlank() ||
            commitSha == null ||
            !COMMIT.matcher(commitSha).matches() ||
            image == null ||
            image.length() > 512 ||
            !IMAGE.matcher(image).matches()
        ) {
            throw new ServiceException(PlatformErrorCode.BUILD_INPUT);
        }
        UpstreamCheckDto check = upstreamProjectService.latestCheck(projectId);
        if (check == null || !commitSha.equals(check.candidate().commitSha())) {
            throw new ServiceException(
                PlatformErrorCode.BUILD_CANDIDATE_CHANGED
            );
        }
        UpstreamCandidateDto candidate = check.candidate();
        String identity = String.join(
            "\n",
            projectId,
            check.repository(),
            candidate.source(),
            candidate.ref(),
            commitSha,
            image
        );
        BuildTaskDo task = new BuildTaskDo();
        task.setId(
            UUID.nameUUIDFromBytes(
                identity.getBytes(StandardCharsets.UTF_8)
            ).toString()
        );
        task.setProjectId(projectId);
        task.setRepository(check.repository());
        task.setSource(candidate.source());
        task.setRefName(candidate.ref());
        task.setCommitSha(commitSha);
        task.setImage(image);
        task.setState("QUEUED");
        task.setQueuedAt(Instant.now().toString());
        try {
            buildTaskMapper.insert(task);
        } catch (DataAccessException exception) {
            BuildTaskDo existing = buildTaskMapper.selectById(task.getId());
            if (existing == null) {
                throw exception;
            }
            return BuildTaskDto.from(existing);
        }
        return BuildTaskDto.from(task);
    }

    @Override
    public List<BuildTaskDto> recent() {
        return buildTaskMapper
            .selectList(
                Wrappers.lambdaQuery(BuildTaskDo.class)
                    .orderByDesc(BuildTaskDo::getQueuedAt, BuildTaskDo::getId)
                    .last("LIMIT 50")
            )
            .stream()
            .map(BuildTaskDto::from)
            .toList();
    }

    @Override
    public BuildClaimDto claim() {
        long now = Instant.now().toEpochMilli();
        buildTaskMapper.update(
            Wrappers.lambdaUpdate(BuildTaskDo.class)
                .eq(BuildTaskDo::getState, "RUNNING")
                .le(BuildTaskDo::getLeaseUntil, now)
                .set(BuildTaskDo::getState, "TIMED_OUT")
        );
        BuildTaskDo task = buildTaskMapper.selectOne(
            Wrappers.lambdaQuery(BuildTaskDo.class)
                .eq(BuildTaskDo::getState, "QUEUED")
                .orderByAsc(BuildTaskDo::getQueuedAt, BuildTaskDo::getId)
                .last("LIMIT 1")
        );
        if (task == null) {
            return null;
        }

        String lease = UUID.randomUUID().toString();
        long until = now + Duration.ofMinutes(20).toMillis();
        int claimed = buildTaskMapper.update(
            Wrappers.lambdaUpdate(BuildTaskDo.class)
                .eq(BuildTaskDo::getId, task.getId())
                .eq(BuildTaskDo::getState, "QUEUED")
                .set(BuildTaskDo::getState, "RUNNING")
                .set(BuildTaskDo::getLeaseId, lease)
                .set(BuildTaskDo::getLeaseUntil, until)
        );
        if (claimed == 0) {
            return null;
        }
        task.setState("RUNNING");
        return new BuildClaimDto(BuildTaskDto.from(task), lease, until);
    }

    @Override
    public BuildTaskDto finish(
        String id,
        String leaseId,
        MultipartFile file
    ) throws Exception {
        BuildTaskDo task = buildTaskMapper.selectById(id);
        if (
            leaseId == null ||
            task == null ||
            !leaseId.equals(task.getLeaseId())
        ) {
            throw new ServiceException(PlatformErrorCode.BUILD_LEASE_LOST);
        }
        if (
            "SUCCEEDED".equals(task.getState()) ||
            "FAILED".equals(task.getState())
        ) {
            return BuildTaskDto.from(task);
        }
        if (
            !"RUNNING".equals(task.getState()) ||
            task.getLeaseUntil() <= Instant.now().toEpochMilli()
        ) {
            throw new ServiceException(PlatformErrorCode.BUILD_LEASE_LOST);
        }

        SpkArtifactDto artifact =
            file == null ? null : packageStore.upload(file);
        String state = artifact == null ? "FAILED" : "SUCCEEDED";
        String artifactId = artifact == null ? null : artifact.getId();
        buildTaskMapper.update(
            Wrappers.lambdaUpdate(BuildTaskDo.class)
                .eq(BuildTaskDo::getId, id)
                .eq(BuildTaskDo::getState, "RUNNING")
                .eq(BuildTaskDo::getLeaseId, leaseId)
                .gt(BuildTaskDo::getLeaseUntil, Instant.now().toEpochMilli())
                .set(BuildTaskDo::getState, state)
                .set(BuildTaskDo::getArtifactId, artifactId)
        );
        BuildTaskDo updated = buildTaskMapper.selectById(id);
        if (
            !"SUCCEEDED".equals(updated.getState()) &&
            !"FAILED".equals(updated.getState())
        ) {
            throw new ServiceException(PlatformErrorCode.BUILD_LEASE_LOST);
        }
        return BuildTaskDto.from(updated);
    }

    @Override
    public BuildTaskDto retry(String id) {
        int changed = buildTaskMapper.update(
            Wrappers.lambdaUpdate(BuildTaskDo.class)
                .eq(BuildTaskDo::getId, id)
                .in(BuildTaskDo::getState, "FAILED", "TIMED_OUT", "CANCELLED")
                .isNull(BuildTaskDo::getArtifactId)
                .set(BuildTaskDo::getState, "QUEUED")
                .set(BuildTaskDo::getQueuedAt, Instant.now().toString())
                .set(BuildTaskDo::getLeaseId, null)
                .set(BuildTaskDo::getLeaseUntil, null)
        );
        BuildTaskDo task = buildTaskMapper.selectById(id);
        if (task == null) {
            throw new ServiceException(PlatformErrorCode.BUILD_TASK_NOT_FOUND);
        }
        if (changed == 0) {
            throw new ServiceException(PlatformErrorCode.BUILD_RETRY_CONFLICT);
        }
        return BuildTaskDto.from(task);
    }

    @Override
    public BuildTaskDto cancel(String id) {
        int changed = buildTaskMapper.update(
            Wrappers.lambdaUpdate(BuildTaskDo.class)
                .eq(BuildTaskDo::getId, id)
                .eq(BuildTaskDo::getState, "QUEUED")
                .set(BuildTaskDo::getState, "CANCELLED")
        );
        BuildTaskDo task = buildTaskMapper.selectById(id);
        if (task == null) {
            throw new ServiceException(PlatformErrorCode.BUILD_TASK_NOT_FOUND);
        }
        if (changed == 0 && !"CANCELLED".equals(task.getState())) {
            throw new ServiceException(PlatformErrorCode.BUILD_CANCEL_CONFLICT);
        }
        return BuildTaskDto.from(task);
    }
}
