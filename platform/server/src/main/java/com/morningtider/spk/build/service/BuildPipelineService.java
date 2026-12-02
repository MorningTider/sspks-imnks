package com.morningtider.spk.build.service;

import com.morningtider.spk.artifact.support.InvalidSpkException;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildPipelineMapper;
import com.morningtider.spk.build.vo.BuildPipelineRequest;
import com.morningtider.spk.build.vo.BuildPipelineVo;
import jakarta.annotation.Resource;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 保存流水线草稿并为确切修订记录审批。
 */
@Service
public class BuildPipelineService {

    private static final Set<String> TEMPLATES = Set.of("maven",
        "npm",
        "pnpm",
        "python");

    @Resource
    private BuildPipelineMapper mapper;

    /**
     * 创建新的不可变流水线修订。
     *
     * @param projectId 项目标识
     * @param request 构建模板及套件配置
     * @return 保存的草稿
     */
    public BuildPipelineVo create(String projectId,
        BuildPipelineRequest request) {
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
        BuildPipelineVo revision = new BuildPipelineVo(UUID.randomUUID().toString(),
            projectId,
            request.template(),
            request.image(),
            request.workDirectory(),
            request.artifactPath(),
            request.packageInfo(),
            request.serviceScript(),
            null);
        if (mapper.insertRevision(revision) != 1) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_NOT_FOUND);
        }
        return revision;
    }

    /**
     * 查询项目的流水线修订。
     *
     * @param projectId 项目标识
     * @return 近期修订
     */
    public List<BuildPipelineVo> list(String projectId) {
        return mapper.findRevisions(projectId);
    }

    /**
     * 确认指定的流水线修订可以用于构建。
     *
     * @param projectId 项目标识
     * @param id 修订标识
     * @param actor 当前管理员
     * @return 已审批修订
     */
    @Transactional
    public BuildPipelineVo approve(String projectId, String id, String actor) {
        BuildPipelineVo revision = mapper.findRevision(projectId, id);
        if (revision == null) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_NOT_FOUND);
        }
        validateMetadata(revision.packageInfo(), revision.serviceScript());
        mapper.approve(projectId, id, actor);
        return mapper.findRevision(projectId, id);
    }

    private void validateMetadata(String packageInfo, String serviceScript) {
        try {
            SpkInspector.inspectInfo(packageInfo);
        } catch (InvalidSpkException exception) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID,
                exception);
        }
        if (!serviceScript.startsWith("#!/") || serviceScript.indexOf('\r') >= 0) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
        }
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
