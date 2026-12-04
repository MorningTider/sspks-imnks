package com.morningtider.spk.build.service.impl;

import com.morningtider.spk.artifact.support.InvalidSpkException;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.entity.BuildPipelineDo;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildPipelineMapper;
import com.morningtider.spk.build.service.BuildPipelineService;
import com.morningtider.spk.upstream.mapper.UpstreamProjectMapper;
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

    private static final int TEMPLATE_SCHEMA_VERSION = 1;
    private static final int CUSTOM_STAGE_SCHEMA_VERSION = 2;
    private static final Set<String> TEMPLATES = Set.of("maven",
        "npm",
        "pnpm",
        "python",
        "compose");

    @Resource
    private BuildPipelineMapper mapper;

    @Resource
    private UpstreamProjectMapper projects;

    @Transactional
    @Override
    public BuildPipelineDto create(String projectId, BuildPipelineDto request) {
        List<BuildPipelineStageDto> stages = request.stages();
        int schemaVersion = stages.isEmpty()
            ? TEMPLATE_SCHEMA_VERSION
            : CUSTOM_STAGE_SCHEMA_VERSION;
        if ((request.schemaVersion() != null &&
                request.schemaVersion() != schemaVersion) ||
            request.template() == null ||
            !TEMPLATES.contains(request.template()) ||
            !validImage(request.image()) ||
            !validPath(request.workDirectory()) ||
            !validPath(request.artifactPath()) ||
            !validText(request.packageInfo()) ||
            !validText(request.serviceScript())) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
        }
        validateStages(stages);
        validateCompose(projectId,
            request.template(),
            request.artifactPath(),
            validateMetadata(request.packageInfo(), request.serviceScript()));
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
            request.postUpgrade(),
            schemaVersion);
        if (mapper.insertRevision(revision) != 1) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_NOT_FOUND);
        }
        mapper.insertSchemaVersion(revision);
        for (int position = 0; position < stages.size(); position++) {
            mapper.insertStage(revision.id(), position, stages.get(position));
        }
        if (revision.preUpgrade() != null || revision.postUpgrade() != null) {
            mapper.insertUpgradeHooks(revision);
        }
        return BuildPipelineDto.from(revision, stages);
    }

    @Override
    public List<BuildPipelineDto> list(String projectId) {
        return mapper
            .findRevisions(projectId)
            .stream()
            .map(this::toDto)
            .toList();
    }

    @Transactional
    @Override
    public BuildPipelineDto approve(String projectId, String id, String actor) {
        BuildPipelineDo revision = mapper.findRevision(projectId, id);
        if (revision == null) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_NOT_FOUND);
        }
        validateCompose(projectId,
            revision.template(),
            revision.artifactPath(),
            validateMetadata(revision.packageInfo(), revision.serviceScript()));
        validateUpgradeScript(revision.preUpgrade());
        validateUpgradeScript(revision.postUpgrade());
        validateStages(mapper.findStages(id));
        mapper.approve(projectId, id, actor);
        return toDto(mapper.findRevision(projectId, id));
    }

    private BuildPipelineDto toDto(BuildPipelineDo revision) {
        return BuildPipelineDto.from(revision,
            mapper.findStages(revision.id()));
    }

    private void validateStages(List<BuildPipelineStageDto> stages) {
        if (stages.size() > 4) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
        }
        for (BuildPipelineStageDto stage : stages) {
            if (stage == null ||
                stage.name() == null ||
                stage.name().isBlank() ||
                stage.name().length() > 40 ||
                !stage.name().matches("[\\p{L}\\p{M}\\p{N} _-]+") ||
                !validImage(stage.image()) ||
                !validPath(stage.workDirectory()) ||
                !validPath(stage.artifactPath()) ||
                !validText(stage.command()) ||
                stage.command().indexOf('\r') >= 0) {
                throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
            }
        }
    }

    private boolean validImage(String image) {
        return (image != null &&
            image.length() <= 512 &&
            image.matches("([a-z0-9][a-z0-9./:_-]*@)?sha256:[0-9a-f]{64}"));
    }

    private void validateCompose(String project,
        String template,
        String artifact,
        Map<String, String> info) {
        if (!"compose".equals(template)) {
            return;
        }
        if (!"CONTAINER_ALLOWED".equals(projects.deploymentPolicy(project)) ||
            !artifact.matches("(?:.*/)?(?:docker-)?compose[.]ya?ml") ||
            !Arrays.stream(info.getOrDefault("install_dep_packages", "").split("\\s*:\\s*")).anyMatch(dependency ->
                dependency.equals("ContainerManager>=1432"))) {
            throw new BuildException(BuildErrorCode.BUILD_COMPOSE_CONFIGURATION_REQUIRED);
        }
    }

    private Map<String, String> validateMetadata(String packageInfo,
        String serviceScript) {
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
        return info;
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
