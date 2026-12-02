package com.morningtider.spk.build.service.impl;

import com.morningtider.spk.artifact.support.InvalidSpkException;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.entity.BuildPipelineDo;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildPipelineMapper;
import com.morningtider.spk.build.service.BuildPipelineService;
import jakarta.annotation.Resource;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 保存流水线草稿并为确切修订记录审批。
 */
@Service
public class BuildPipelineServiceImpl implements BuildPipelineService {

    private static final Set<String> TEMPLATES = Set.of("maven",
        "npm",
        "pnpm",
        "python");

    @Resource
    private BuildPipelineMapper mapper;

    @Transactional
    @Override
    public BuildPipelineDto create(String projectId, BuildPipelineDto request) {
        if (request.template() == null ||
            !TEMPLATES.contains(request.template()) ||
            request.image() == null ||
            request.image().length() > 512 ||
            !request
                .image()
                .matches("([a-z0-9][a-z0-9./:_-]*@)?sha256:[0-9a-f]{64}") ||
            !validPath(request.workDirectory()) ||
            !validPath(request.artifactPath()) ||
            !validText(request.packageInfo()) ||
            !validText(request.serviceScript())) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
        }
        validateMetadata(request.packageInfo(), request.serviceScript());
        validateUpgradeScript(request.preUpgrade());
        validateUpgradeScript(request.postUpgrade());
        BuildPipelineDo revision = new BuildPipelineDo(UUID.randomUUID().toString(),
            projectId,
            request.template(),
            request.image(),
            request.workDirectory(),
            request.artifactPath(),
            request.packageInfo(),
            request.serviceScript(),
            null,
            request.preUpgrade(),
            request.postUpgrade());
        if (mapper.insertRevision(revision) != 1) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_NOT_FOUND);
        }
        if (revision.preUpgrade() != null || revision.postUpgrade() != null) {
            mapper.insertUpgradeHooks(revision);
        }
        return BuildPipelineDto.from(revision);
    }

    @Override
    public List<BuildPipelineDto> list(String projectId) {
        return mapper
            .findRevisions(projectId)
            .stream()
            .map(BuildPipelineDto::from)
            .toList();
    }

    @Transactional
    @Override
    public BuildPipelineDto approve(String projectId, String id, String actor) {
        BuildPipelineDo revision = mapper.findRevision(projectId, id);
        if (revision == null) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_NOT_FOUND);
        }
        validateMetadata(revision.packageInfo(), revision.serviceScript());
        validateUpgradeScript(revision.preUpgrade());
        validateUpgradeScript(revision.postUpgrade());
        mapper.approve(projectId, id, actor);
        return BuildPipelineDto.from(mapper.findRevision(projectId, id));
    }

    private void validateMetadata(String packageInfo, String serviceScript) {
        Map<String, String> info;
        try {
            info = SpkInspector.inspectInfo(packageInfo);
        } catch (InvalidSpkException exception) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID,
                exception);
        }
        if (info.getOrDefault("description", "").isBlank() ||
            info.getOrDefault("maintainer", "").isBlank() ||
            !isDsmSevenOrNewer(info.getOrDefault("os_min_ver", ""))) {
            throw new BuildException(BuildErrorCode.BUILD_DSM_INFO_REQUIRED);
        }
        if (!serviceScript.startsWith("#!/") || serviceScript.indexOf('\r') >= 0) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
        }
    }

    private void validateUpgradeScript(String script) {
        if (script != null &&
            (!validText(script) ||
                !script.startsWith("#!/") ||
                script.indexOf('\r') >= 0)) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
        }
    }

    private boolean isDsmSevenOrNewer(String version) {
        if (!version.matches("[0-9]{1,3}[.][0-9]{1,3}(?:[.][0-9]{1,3})?-[0-9]{1,10}")) {
            return false;
        }
        String[] parts = version.split("[.-]");
        int major = Integer.parseInt(parts[0]);
        int minor = Integer.parseInt(parts[1]);
        long build = Long.parseLong(parts[parts.length - 1]);
        return major > 7 || (major == 7 && (minor > 0 || build >= 40000));
    }

    private boolean validPath(String path) {
        return (path != null &&
            path.matches("[A-Za-z0-9_.@/+ -]{1,512}") &&
            !path.startsWith("/") &&
            Arrays.stream(path.split("/")).noneMatch(".."::equals));
    }

    private boolean validText(String text) {
        return (text != null &&
            !text.isBlank() &&
            text.length() <= 16_384 &&
            text.indexOf(0) < 0);
    }
}
