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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** 按租约实际可用的传输方式裁剪出口，并按本次启动时的部署授权验证。 */
@Component
public class WorkerRoutePolicy {

    private static final Pattern LINE = Pattern.compile("\\R");
    private static final String CACHE = "# sspks-cache=project\n";
    private static final String WHEELS = "# spk:python-wheels";
    private static final Pattern WHEEL_PIN = Pattern.compile("([a-zA-Z0-9](?:[a-zA-Z0-9._-]{0,178}[a-zA-Z0-9])?)==([0-9]+(?:\\.[0-9]+)*(?:\\.post[0-9]+)?)");

    @Resource
    private DeploymentProxies approved;

    /** 预热租约只需要 Docker Hub 官方镜像的拉取标识。 */
    public ResourceFetchSettings forImage(ResourceFetchSettings fetch,
        ServicePolicy policy,
        String image) {
        return checked(fetch.routed(new WorkerRoutes(null,
                    null,
                    null,
                    official(image) ? policy.imageMirror() : null,
                    approved.digest())));
    }

    /** 使用已冻结的流水线和归档输入决定能否拉取源码、下载依赖或访问 GitHub。 */
    public ResourceFetchSettings forTask(ResourceFetchSettings fetch,
        ServicePolicy policy,
        BuildTaskDo task,
        BuildPipelineDto pipeline,
        BuildScriptDto script,
        String sourceArchive,
        String applicationArchive) {
        return forTask(fetch,
            policy,
            task,
            pipeline,
            script,
            sourceArchive,
            applicationArchive,
            false);
    }

    /** 自动适配的脚本在本地基础镜像之外还可能使用已授权的 Docker Hub 工具镜像。 */
    public ResourceFetchSettings forTask(ResourceFetchSettings fetch,
        ServicePolicy policy,
        BuildTaskDo task,
        BuildPipelineDto pipeline,
        BuildScriptDto script,
        String sourceArchive,
        String applicationArchive,
        boolean enableMirror) {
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
        boolean dependency =
            !packageOnly &&
            (automaticSources(pipeline) ||
                (!task.isReplay() && pythonWheels(pipeline)));
        boolean mirror =
            !packageOnly &&
            (enableMirror ||
                schema == BuildPipelineDto.AUTO_VERIFY ||
                official(task.getImage()) ||
                (script != null && official(script.image())));
        if (!packageOnly) {
            List<BuildPipelineStageDto> stages =
                pipeline == null ? List.of() : pipeline.stages();
            for (BuildPipelineStageDto stage : stages) {
                mirror |= official(stage.image());
                github |= directive(stage.command(), "release");
                dependency |= directive(stage.command(), "https");
            }
            if (script != null) {
                github |= directive(script.command(), "release");
                dependency |= directive(script.command(), "https");
            }
        }
        return checked(fetch.routed(new WorkerRoutes(git ? policy.gitProxy() : null,
                    github ? policy.githubProxy() : null,
                    dependency ? policy.dependencyProxy() : null,
                    mirror ? policy.imageMirror() : null,
                    approved.digest())));
    }

    /**
     * 识别需要自动解析依赖的通用工具链步骤。预设镜像不申请额外出口。
     *
     * @param pipeline 执行修订
     * @return 是否需下发自动解析策略
     */
    public static boolean automaticSources(BuildPipelineDto pipeline) {
        if (pipeline != null &&
            Integer.valueOf(BuildPipelineDto.AUTO_VERIFY).equals(pipeline.schemaVersion())) return true;
        return (pipeline != null &&
            Integer.valueOf(BuildPipelineDto.AUTOMATIC_TOOLS).equals(pipeline.schemaVersion()) &&
            pipeline
                .stages()
                .stream()
                .anyMatch(stage ->
                        stage.autoToolchain() != null &&
                        !stage.autoToolchain().isBlank() &&
                        !stage.autoToolchain().startsWith("preset:")));
    }

    /**
     * 判断是否包含独立的 Python wheel 输入。
     *
     * @param pipeline 执行修订
     * @return 是否需核对执行端能力和 Python 来源
     */
    public static boolean pythonWheels(BuildPipelineDto pipeline) {
        return (pipeline != null &&
            pipeline
                .stages()
                .stream()
                .anyMatch(WorkerRoutePolicy::declaresWheels));
    }

    /**
     * 与 Worker 的 prepare_wheels 一致，只接受 BuildKit 声明行，拒绝重复声明或依赖归档冲突。
     *
     * @param stage 已审批的步骤
     * @return 是否声明了准确的 Python 版本及锁定依赖
     */
    public static boolean declaresWheels(BuildPipelineStageDto stage) {
        if (!"buildkit-shell".equals(stage.executor()) ||
            stage.dependencyArchiveSha256() != null ||
            stage.dependencyInput() != null) return false;
        String command = stage.command();
        if (command.startsWith(CACHE)) command = command.substring(CACHE.length());
        if (!command.startsWith(WHEELS)) return false;
        String[] lines = command.split("\\R|[\\x1c-\\x1e]");
        for (int index = 1; index < lines.length; index++) {
            if (lines[index].startsWith(WHEELS)) return false;
        }
        String[] fields = lines[0].split("(?U)\\s+");
        if (fields.length < 4 ||
            fields.length > 35 ||
            !"spk:python-wheels".equals(fields[1]) ||
            !fields[2].matches("3\\.[1-9][0-9]?")) return false;
        Set<String> names = new HashSet<>();
        for (int index = 3; index < fields.length; index++) {
            if (fields[index].length() > 302) return false;
            Matcher pin = WHEEL_PIN.matcher(fields[index]);
            if (!pin.matches() ||
                pin.group(2).length() > 120 ||
                !names.add(pin
                        .group(1)
                        .toLowerCase(Locale.ROOT)
                        .replaceAll("[._-]+", "-"))) return false;
        }
        return true;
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
            if (!Objects.equals(routes.catalog(), approved.digest())) throw new BuildException(BuildErrorCode.WORKER_ROUTE_REVOKED);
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
