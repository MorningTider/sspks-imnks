package com.morningtider.spk.build.service;

import com.morningtider.spk.build.dto.BuildAttemptLogDetailDto;
import com.morningtider.spk.build.dto.BuildAttemptPhaseDetailDto;
import com.morningtider.spk.build.dto.BuildChangelogDto;
import com.morningtider.spk.build.dto.BuildClaimDto;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto;
import com.morningtider.spk.build.dto.BuildHistoryDto;
import com.morningtider.spk.build.dto.BuildProgressDto;
import com.morningtider.spk.build.dto.BuildRecoveryDto;
import com.morningtider.spk.build.dto.BuildScriptDto;
import com.morningtider.spk.build.dto.BuildScriptFilesDto.Source;
import com.morningtider.spk.build.dto.BuildScriptValuesDto;
import com.morningtider.spk.build.dto.BuildTaskDto;
import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import java.util.List;
import java.util.Map;
import org.springframework.web.multipart.MultipartFile;

/**
 * 管理平台构建队列。
 */
public interface BuildTaskService {
    /**
     * 删除已结束且没有独立 SPK 或其他使用者的构建任务。
     *
     * @param id 构建任务标识
     */
    void delete(String id);
    /**
     * 固定最近检测的候选与镜像，并将任务入队。
     *
     * @param projectId 已保存项目的标识
     * @param commitSha 管理员选择的完整提交标识
     * @param pipelineRevisionId 可选的已审批流水线修订
     * @param image 镜像摘要引用或完整本地镜像 ID
     * @param packageVersion 可选的 SPK 版本，仓库脚本模式下用于核对产物
     * @param applicationVersion 可选的应用版本快照
     * @return 新任务或同一组构建输入的已有任务
     */
    BuildTaskDto enqueue(String projectId,
        String commitSha,
        String image,
        String pipelineRevisionId,
        String packageVersion,
        String applicationVersion);

    BuildTaskDto enqueueForAutomation(String projectId,
        String commitSha,
        String pipelineRevisionId,
        String packageVersion);

    /**
     * 从已保存的流程快照领取源码，提交固定构建配方或独立脚本。
     *
     * @param projectId 项目标识
     * @param checked 流程固定的 Git 候选
     * @param pipelineRevisionId 已审批的构建配方
     * @param version 套件版本覆盖
     * @param changelog 本次组包的更新说明，空值保留配方原文
     * @param script 独立脚本，构建配方任务留空
     * @param executionKey 脚本节点本次执行的唯一标识
     * @param output 是否要求脚本输出文件
     * @param inputs 已固定的文件来源
     * @param values 已固定的结构化输入和输出声明
     * @param archives 命名输入及本次运行固定的归档摘要
     * @param applicationTarget 应用节点由矩阵或下游组包修订确定的目标平台
     * @return 可恢复的 Worker 任务
     */
    BuildTaskDto enqueueWorkflow(String projectId,
        UpstreamCheckDto checked,
        String pipelineRevisionId,
        String version,
        BuildChangelogDto changelog,
        BuildScriptDto script,
        String executionKey,
        boolean output,
        List<Source> inputs,
        BuildScriptValuesDto values,
        Map<String, String> archives,
        String applicationTarget);

    /**
     * 读取构建节点已完成的应用归档。
     *
     * @param id 构建任务标识
     * @return 归档信息
     */
    BuildDependencyArchiveDto applicationOutput(String id);

    /**
     * 查询最近的构建任务。
     *
     * @return 按入队时间倒序排列的任务
     */
    List<BuildTaskDto> recent();

    /**
     * 对完整的构建历史进行筛选和分页，汇总项目范围内的各个状态。
     *
     * @param projectId 项目标识，可留空查询全部项目
     * @param state 任务状态，可留空查询全部状态
     * @param page 从 1 开始的页码
     * @return 本页任务、状态计数和项目筛选项
     */
    BuildHistoryDto history(String projectId, String state, int page);

    /**
     * 查询指定安装包的构建来源。
     *
     * @param artifactId 安装包标识
     * @return 产出该安装包的成功构建任务
     */
    List<BuildTaskDto> findByArtifact(String artifactId);

    /** 查询队列是否有待执行的构建。 */
    boolean hasQueued();

    /**
     * 领取最早的排队任务，回收已过期的运行租约。
     *
     * @param platformPipeline Worker 是否支持平台管理的流水线
     * @param spkVersionOverride Worker 是否支持任务指定的 SPK 版本
     * @param pipelineSchemaVersion Worker 支持的最高流水线格式版本
     * @param upgradeHooks Worker 是否支持自定义升级脚本
     * @param httpsGit Worker 是否支持通用 HTTPS Git 拉取
     * @param heartbeat Worker 是否支持短租约心跳
     * @param composePipeline Worker 是否支持 Compose 流水线
     * @param worker 已认证的执行节点账号
     * @return 构建任务及租约，队列为空时返回空
     */
    BuildClaimDto claim(boolean platformPipeline,
        boolean spkVersionOverride,
        int pipelineSchemaVersion,
        boolean upgradeHooks,
        boolean httpsGit,
        boolean heartbeat,
        boolean composePipeline,
        String worker);

    /** 领取任务时同时声明是否支持独立脚本。 */
    BuildClaimDto claim(boolean platformPipeline,
        boolean spkVersionOverride,
        int pipelineSchemaVersion,
        boolean upgradeHooks,
        boolean httpsGit,
        boolean heartbeat,
        boolean composePipeline,
        boolean scriptTasks,
        String worker);

    /** 领取任务时声明是否支持脚本文件交接协议。 */
    BuildClaimDto claim(boolean platformPipeline,
        boolean spkVersionOverride,
        int pipelineSchemaVersion,
        boolean upgradeHooks,
        boolean httpsGit,
        boolean heartbeat,
        boolean composePipeline,
        boolean scriptTasks,
        boolean scriptFiles,
        String worker);

    /** 领取任务时同时声明能否传递结构化脚本值。 */
    BuildClaimDto claim(boolean platformPipeline,
        boolean spkVersionOverride,
        int pipelineSchemaVersion,
        boolean upgradeHooks,
        boolean httpsGit,
        boolean heartbeat,
        boolean composePipeline,
        boolean scriptTasks,
        boolean scriptFiles,
        boolean scriptValues,
        String worker);

    /** 根据注册的执行平台领取对应任务，未声明平台的旧执行器仅支持 amd64。 */
    BuildClaimDto claim(boolean platformPipeline,
        boolean spkVersionOverride,
        int pipelineSchemaVersion,
        boolean upgradeHooks,
        boolean httpsGit,
        boolean heartbeat,
        boolean composePipeline,
        boolean scriptTasks,
        boolean scriptFiles,
        boolean scriptValues,
        String worker,
        String targetPlatform);

    /** 旧执行器仅声明首版私有目录能力。 */
    BuildClaimDto claim(boolean platformPipeline,
        boolean spkVersionOverride,
        int pipelineSchemaVersion,
        boolean upgradeHooks,
        boolean httpsGit,
        boolean heartbeat,
        boolean composePipeline,
        boolean scriptTasks,
        boolean scriptFiles,
        boolean scriptValues,
        String worker,
        String targetPlatform,
        String dependencySourcesSha256,
        boolean pythonWheels,
        boolean dependencyCatalog);

    /**
     * 领取时核对 Worker 的依赖源目录，旧版仅能领取不需新策略的任务。
     *
     * @param platformPipeline 执行平台流水线
     * @param spkVersionOverride 覆盖套件版本
     * @param pipelineSchemaVersion 流水线版本
     * @param upgradeHooks 支持升级钩子
     * @param httpsGit 支持 HTTPS Git
     * @param heartbeat 支持心跳
     * @param composePipeline 支持组合流水线
     * @param scriptTasks 支持脚本
     * @param scriptFiles 支持脚本文件
     * @param scriptValues 支持结构化脚本值
     * @param worker Worker 账号
     * @param targetPlatform 目标架构
     * @param dependencySourcesSha256 Worker 部署授权摘要，可空
     * @param pythonWheels Worker 是否支持 BuildKit 离线 Python wheel
     * @param dependencyCatalog Worker 能否读取按摘要保存的依赖目录
     * @param dependencyCatalogV2 Worker 能否解析包含默认源的完整受管目录
     * @param buildkitPnpmRevisions Worker 已授权使用 pnpm 依赖准备的 BuildKit 修订清单
     * @return 本次租约或空
     */
    BuildClaimDto claim(boolean platformPipeline,
        boolean spkVersionOverride,
        int pipelineSchemaVersion,
        boolean upgradeHooks,
        boolean httpsGit,
        boolean heartbeat,
        boolean composePipeline,
        boolean scriptTasks,
        boolean scriptFiles,
        boolean scriptValues,
        String worker,
        String targetPlatform,
        String dependencySourcesSha256,
        boolean pythonWheels,
        boolean dependencyCatalog,
        boolean dependencyCatalogV2,
        String buildkitPnpmRevisions);

    /**
     * 为支持心跳且仍有效的租约续期。
     *
     * @param id 任务标识
     * @param leaseId 当前有效租约
     * @param phase 当前阶段，旧执行端可省略
     */
    default void heartbeat(String id, String leaseId, String phase) {
        heartbeat(id, leaseId, phase, null);
    }

    /**
     * 续约并保存当前有效尝试的日志尾部，统一过滤试构建输出。
     *
     * @param id 任务标识
     * @param leaseId 有效租约
     * @param phase 当前执行阶段
     * @param logTail 日志片段
     * @return 可用于实时推送的日志，试构建始终返回空值
     */
    String heartbeat(String id, String leaseId, String phase, String logTail);

    /**
     * 查询构建状态和有效租约报告的阶段。
     *
     * @param id 任务标识
     * @return 当前状态及步骤名称
     */
    BuildProgressDto progress(String id);

    /**
     * 在构建详情中显示补试的已知条件与剩余额度，不执行调度。
     *
     * @param task 当前任务快照
     * @return 失败或超时任务的补试说明，其他状态为空
     */
    BuildRecoveryDto recovery(BuildTaskDto task);

    /**
     * 在领取事务中登记新协议的执行许可。
     *
     * @param leaseId 已由平台签发的租约
     */
    void reserveExecution(String leaseId);

    /**
     * 有效租约仅可在执行前取得一次许可。提交后即使响应丢失也不再自动转派。
     *
     * @param id 任务标识
     * @param leaseId 绑定执行账号的租约
     */
    void grantExecution(String id, String leaseId);

    /**
     * 用当前任务和所属尝试的执行许可判断是否在放行前因资源不足或失联而中止。
     *
     * @param task 本次构建状态
     * @return 当前尝试确定没有执行项目命令
     */
    boolean unstartedPreparation(BuildTaskDto task);

    /**
     * 失效任务只有在未领取或当前尝试缺少放行许可时才进入补试判断。
     *
     * @param id 任务标识
     * @return 经平台记录确认仍处在准备阶段
     */
    boolean safeToRecoverTimeout(String id);

    /**
     * 判断本轮尝试是否在领取前就因排队超时结束。
     *
     * @param id 构建任务标识
     * @return 已超时且没有分配过租约
     */
    boolean expiredInQueue(String id);

    /**
     * 读取有效租约允许用于拉取源码的凭证。
     *
     * @param id 任务标识
     * @param leaseId 领取时返回的租约
     * @return Git 认证信息，公开仓库返回空
     */
    GitRepositoryAccessDto gitAccess(String id, String leaseId);

    /**
     * 结束指定租约并保存成功产物或失败状态。
     *
     * @param id 任务标识
     * @param leaseId 本次领取的租约标识
     * @param failureStage 失败阶段，旧 Worker 可省略
     * @param phaseTrace 阶段和耗时，旧 Worker 可省略
     * @param actualImageId Docker 实际镜像 ID，旧 Worker 可省略
     * @param actualImagePlatform Docker 报告的镜像平台，可为空
     * @param recipeSha256 实际执行的配方摘要，旧 Worker 可省略
     * @param buildLog 构建输出预览，可为空
     * @param archiveLog gzip 日志归档，可为空
     * @param file 成功构建的 SPK，失败时为空
     * @return 已结束的任务
     * @throws Exception 产物无法校验或保存时抛出
     */
    BuildTaskDto finish(String id,
        String leaseId,
        String recipeSha256,
        String failureStage,
        List<String> phaseTrace,
        String actualImageId,
        String actualImagePlatform,
        MultipartFile buildLog,
        MultipartFile archiveLog,
        MultipartFile file) throws Exception;

    /** 回传构建结果，或确认独立脚本以退出码零完成。 */
    BuildTaskDto finish(String id,
        String leaseId,
        String recipeSha256,
        String failureStage,
        List<String> phaseTrace,
        String actualImageId,
        String actualImagePlatform,
        MultipartFile buildLog,
        MultipartFile archiveLog,
        MultipartFile file,
        boolean scriptSucceeded) throws Exception;

    /** 原子回传脚本结果、文件与结构化值。 */
    BuildTaskDto finish(String id,
        String leaseId,
        String recipeSha256,
        String failureStage,
        List<String> phaseTrace,
        String actualImageId,
        String actualImagePlatform,
        MultipartFile buildLog,
        MultipartFile archiveLog,
        MultipartFile file,
        boolean scriptSucceeded,
        MultipartFile valuesOutput) throws Exception;

    /**
     * 将失败、超时或已取消的构建按原有输入重新排队。
     *
     * @param id 构建任务标识
     * @return 重新入队的任务
     */
    BuildTaskDto retry(String id);

    /**
     * 取消排队或正在运行的构建任务。
     *
     * @param id 构建任务标识
     * @return 正在取消或已取消的任务
     */
    BuildTaskDto cancel(String id);

    /** 请求停止构建，返回是否还在等待 Worker 确认退出。 */
    boolean cancelIfActive(String id);
    /**
     * 查询任务最近尝试的阶段时间线。
     *
     * @param id 任务标识
     * @return 最近的尝试阶段
     */
    List<BuildAttemptPhaseDetailDto> phases(String id);
    /**
     * 查询构建任务最近的执行输出。
     *
     * @param id 构建任务标识
     * @return 按尝试区分的输出
     */
    List<BuildAttemptLogDetailDto> logs(String id);

    /**
     * 下载指定任务一次构建的日志归档。
     *
     * @param id 任务标识
     * @param attempt 尝试标识
     * @return gzip 归档字节
     */
    byte[] logArchive(String id, String attempt);
}
