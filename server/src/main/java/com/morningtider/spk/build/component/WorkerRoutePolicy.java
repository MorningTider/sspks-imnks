package com.morningtider.spk.build.component;

import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.dto.BuildScriptDto;
import com.morningtider.spk.build.entity.BuildTaskDo;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.platform.component.DeploymentProxies;
import com.morningtider.spk.platform.dto.ResourceFetchSettings;
import com.morningtider.spk.platform.dto.ResourceFetchSettings.WorkerRoutes;
import com.morningtider.spk.platform.dto.ServicePolicy;
import jakarta.annotation.Resource;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** 按租约实际可用的传输方式裁剪出口，并按本次启动时的部署授权验证。 */
@Component
public class WorkerRoutePolicy {

    private static final Pattern LINE = Pattern.compile("\\R");

    @Resource
    private DeploymentProxies approved;

    /** 预热租约只需要 Docker Hub 官方镜像的拉取标识。 */
    public ResourceFetchSettings forImage(ResourceFetchSettings fetch,
        ServicePolicy policy,
        String image) {
        return checked(fetch.routed(new WorkerRoutes(null,
                    null,
                    null,
                    official(image) ? policy.imageMirror() : null)));
    }

    /** 使用已冻结的流水线和归档输入决定能否拉取源码、下载依赖或访问 GitHub。 */
    public ResourceFetchSettings forTask(ResourceFetchSettings fetch,
        ServicePolicy policy,
        BuildTaskDo task,
        BuildPipelineDto pipeline,
        BuildScriptDto script,
        String sourceArchive,
        String applicationArchive) {
        boolean packageOnly = applicationArchive != null;
        boolean git =
            !"WORKSPACE".equals(task.getSource()) &&
            (packageOnly
                ? pipeline != null &&
                  pipeline.packageIconSource() != null &&
                  !pipeline.packageIconSource().isBlank() &&
                  !"UPLOAD".equals(pipeline.packageIconSource()) &&
                  !"PAYLOAD".equals(pipeline.packageIconSource())
                : sourceArchive == null);
        int schema =
            pipeline != null && pipeline.schemaVersion() != null
                ? pipeline.schemaVersion()
                : 0;
        boolean github =
            git &&
            task.getGitCredentialId() == null &&
            task.getRepository() != null &&
            task.getRepository().startsWith("https://github.com/") &&
            Boolean.TRUE.equals(fetch.workerGit().archiveFallback()) &&
            (policy.gitProxy() == null ||
                "@direct".equals(policy.gitProxy())) &&
            (packageOnly ||
                (schema != BuildPipelineDto.BUILDKIT_TOOLS &&
                    schema != BuildPipelineDto.BUILDKIT_SCHEMA_VERSION &&
                    schema != BuildPipelineDto.LIMITED_BUILDKIT));
        boolean dependency = false;
        boolean mirror =
            !packageOnly &&
            (official(task.getImage()) ||
                (script != null && official(script.image())));
        if (!packageOnly) {
            List<BuildPipelineStageDto> stages =
                pipeline == null ? List.of() : pipeline.stages();
            for (BuildPipelineStageDto stage : stages) {
                mirror |= official(stage.image());
                github |= directive(stage.command(), "release");
                dependency |=
                    directive(stage.command(), "https") ||
                    (schema == BuildPipelineDto.AUTOMATIC_TOOLS &&
                        stage.autoToolchain() != null &&
                        !stage.autoToolchain().startsWith("preset:") &&
                        !stage.autoToolchain().isBlank());
            }
            if (script != null) {
                github |= directive(script.command(), "release");
                dependency |= directive(script.command(), "https");
            }
        }
        return checked(fetch.routed(new WorkerRoutes(git ? policy.gitProxy() : null,
                    github ? policy.githubProxy() : null,
                    dependency ? policy.dependencyProxy() : null,
                    mirror ? policy.imageMirror() : null)));
    }

    private boolean directive(String command, String kind) {
        return (command != null &&
            LINE.splitAsStream(command)
                .takeWhile(line -> line.isBlank() || line.startsWith("#"))
                .anyMatch(line -> line.startsWith("# sspks-" + kind + "=")));
    }

    private boolean official(String image) {
        return image != null && image.startsWith("docker.io/library/");
    }

    /** 本地执行器交接前也需验证。已撤销的出口不能退回旧 Worker 的本地配置。 */
    public ResourceFetchSettings checked(ResourceFetchSettings fetch) {
        WorkerRoutes routes = fetch.network();
        if (routes == null) return fetch;
        try {
            approved.resolve(routes.git(), null);
            approved.resolve(routes.github(), null);
            approved.resolve(routes.dependency(), null);
            if (routes.imageMirror() != null) approved.mirror(routes.imageMirror());
        } catch (BuildException invalid) {
            throw new BuildException(BuildErrorCode.WORKER_ROUTE_REVOKED);
        }
        return fetch;
    }
}
