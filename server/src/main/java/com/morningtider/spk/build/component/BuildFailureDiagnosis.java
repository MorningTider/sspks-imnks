package com.morningtider.spk.build.component;

import com.morningtider.spk.build.dto.BuildAttemptLogDetailDto;
import com.morningtider.spk.build.dto.BuildAttemptLogDto;
import com.morningtider.spk.build.dto.BuildLogMetrics;
import com.morningtider.spk.build.mapper.BuildTaskMapper;
import com.morningtider.spk.build.support.BuildAttemptLogCodec;
import jakarta.annotation.Resource;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** 用受控阶段和失败尝试的日志特征生成提示。日志只能辅助诊断，不能决定重试。 */
@Component
public class BuildFailureDiagnosis {

    private static final Set<String> TRANSIENT = Set.of("source-transient",
        "docker-transient",
        "dependency-transient");
    private static final Pattern CUSTOM = Pattern.compile("custom-stage-([1-9]|1[0-2])");

    @Resource
    private BuildTaskMapper tasks;

    @Resource
    private BuildAttemptLogCodec codec;

    /**
     * 判断是否为命令执行前的临时故障。接收回传时还必须验证完整的阶段顺序。
     *
     * @param stage Worker 的失败阶段
     * @return 是否可以进入调度补试判断
     */
    public static boolean transientPreparation(String stage) {
        return stage != null && TRANSIENT.contains(stage);
    }

    /**
     * 返回固定文案，不把日志、命令、仓库或本地路径拼入运行记录。
     *
     * @param id 构建任务标识
     * @param stage 已保存的失败阶段
     * @param completedAt 节点完成时间，查询当前任务时为空
     * @return 供工作台展示的原因和处理提示
     */
    public String reason(String id, String stage, Long completedAt) {
        if (stage == null) return "未收到失败阶段，请查看构建日志";
        Matcher custom = CUSTOM.matcher(stage);
        if (custom.matches()) return ("构建步骤 " +
            custom.group(1) +
            "，" +
            fromLog(id, stage, completedAt, "命令执行失败，请查看该步骤日志"));
        return switch (stage) {
            case "source-transient" -> "源码传输中断或超时";
            case "source-auth" -> "源码访问授权失败，请检查 Git 凭证及仓库权限";
            case "source-integrity" -> "源码校验失败，请核对固定提交和源码摘要";
            case "source-archive" -> "Git 归档失败，请核对 Worker 的 Git 版本和归档参数";
            case "docker-transient" -> "执行命令前 Docker 连接或镜像传输中断";
            case "dependency-transient" -> "执行命令前依赖下载中断或超时";
            case "dependency-integrity" -> "依赖校验失败，请核对锁文件、依赖来源和摘要";
            case "dependency-auth" -> "依赖源授权或 TLS 校验失败，请检查依赖源凭证及证书";
            case "dependency-missing" -> "已授权依赖源未找到所需文件，请核对版本、架构和来源配置";
            case "resource-exhausted" -> fromLog(id,
                stage,
                completedAt,
                "构建资源不足，请检查 Worker 和 Docker 的可用内存及磁盘空间");
            case "docker-mount" -> mountFailure();
            case "fetch-source" -> fromLog(id,
                stage,
                completedAt,
                "拉取源码失败，请核对仓库地址和固定提交");
            case "prepare-workspace" -> fromLog(id,
                stage,
                completedAt,
                "工作区准备失败，请核对 Worker 授权清单、目录权限与空间");
            case "prepare-archive" -> "读取应用归档失败，请检查上游产物绑定";
            case
                "prepare-icon",
                "render-icon" -> "准备套件图标失败，请核对图标路径和格式";
            case "prepare-toolchain" -> fromLog(id,
                stage,
                completedAt,
                "准备工具链失败，请核对已锁定的版本、目标架构和可信目录");
            case "prepare-dependencies" -> fromLog(id,
                stage,
                completedAt,
                "自动准备依赖失败，请核对项目声明、依赖源顺序和下载日志");
            case "build-spk" -> fromLog(id,
                stage,
                completedAt,
                "执行构建命令失败，请查看构建日志");
            case "check-image" -> fromLog(id,
                stage,
                completedAt,
                "检查构建镜像失败，请核对镜像及架构");
            case "assemble-spk" -> "组装 SPK 失败，请检查 INFO 和套件脚本";
            case "validate-spk" -> fromLog(id,
                stage,
                completedAt,
                "SPK 校验失败，请查看校验日志及包内运行记录");
            case "read-recipe-digest" -> "读取构建配方摘要失败";
            case "archive-application" -> "生成应用归档失败，请核对输出目录";
            case "upload-archive" -> "回传应用归档失败，请查看回传记录";
            case "upload-spk" -> "平台拒绝接收 SPK，请查看回传记录";
            case "report-script" -> "回传脚本结果失败，请核对脚本输出";
            default -> "无法识别失败阶段，请查看构建日志";
        };
    }

    private String fromLog(String id,
        String stage,
        Long completedAt,
        String fallback) {
        if (id == null) return fallback;
        BuildAttemptLogDto preview = tasks.failurePreview(id,
            stage,
            completedAt);
        if (preview == null || preview.output() == null) return fallback;
        BuildAttemptLogDetailDto detail = codec.decode(preview);
        String category = BuildLogMetrics.summarize(detail,
            true,
            stage).category();
        if (category == null) return fallback;
        return switch (category) {
            case "网络配置校验失败" -> "网络配置校验失败，请在「服务连接与代理」检查已登记出口及平台与 Worker 的共享目录";
            case "依赖源配置校验失败" -> "依赖源配置校验失败，请在「依赖源」核对目录修订、仓库授权和代理";
            case "验收配置校验失败" -> "验收配置校验失败，请核对 Worker 验收基线和已审批的规则修订";
            case "后续步骤依赖传输中断" -> "已有命令执行，请核对依赖下载记录和已完成步骤的影响，再决定是否手动重试";
            case "执行超时" -> "执行超时，请核对失败步骤的耗时和超时设置";
            case "编译错误" -> "编译错误，请从日志定位首条编译诊断，核对源码和编译参数后再构建";
            case "Docker 存储空间不足" -> "Docker 存储空间或配额不足，请核对引擎磁盘限额及可回收的构建资源";
            case "磁盘不足" -> "磁盘不足，请检查 Worker 工作目录、缓存可用空间及磁盘预留";
            case "构建容器内存超限", "BuildKit 容器内存超限" -> category +
                "，Docker 已确认 OOMKilled。请核对容器额度，降低构建并发或改用内存充足的 Worker 后再手动重试";
            case "内存不足" -> "内存分配失败，请核对宿主机和进程可用内存";
            case "没有匹配的可信工具版本" -> "请在项目环境适配中同步可信目录，核对目标架构、版本范围和镜像变体";
            case "构建工具版本不兼容" -> "请核对当前提交的工具声明、已锁版本和项目允许升级的范围";
            case "构建工具缺失" -> "请检查执行镜像中的命令和 PATH，添加含所需编译器或解释器的候选";
            case "系统库或头文件缺失" -> "请在候选环境中提供开发库，检查 pkg-config、头文件及链接路径";
            case "项目依赖缺失" -> "请核对项目锁文件、依赖归档和当前解释器的依赖目录";
            case "Docker 挂载失败" -> mountFailure();
            case "Git 归档参数不受支持" -> "当前 Git 不支持归档参数 --mtime，请核对 Worker 的 Git 版本";
            case "Python 依赖无匹配版本" -> "pip 未找到兼容的依赖版本，请核对包索引、版本约束、Python 版本和架构";
            default -> category + "，请查看该阶段日志";
        };
    }

    private String mountFailure() {
        return "Docker 挂载失败，请检查 Worker 临时目录是否存在且已共享给 Docker";
    }
}
