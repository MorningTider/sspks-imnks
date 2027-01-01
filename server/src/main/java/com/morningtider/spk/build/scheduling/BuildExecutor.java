package com.morningtider.spk.build.scheduling;

import com.morningtider.spk.build.dto.BuildCapacity;
import com.morningtider.spk.build.dto.BuildClaimDto;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.ProcessSample;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Resources;
import com.morningtider.spk.build.dto.BuildImageDto;
import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import java.io.IOException;
import java.util.List;
import org.springframework.web.multipart.MultipartFile;

/**
 * 本机构建执行器。调度器通过预检获知可领取的任务类型。
 */
public interface BuildExecutor {
    /**
     * 预检构建环境并准备一次执行。
     *
     * @return 执行会话，预检未完成时为 null
     * @throws IOException 无法启动构建工具
     * @throws InterruptedException 等待预检时被中断
     */
    public Session prepare() throws IOException, InterruptedException;

    /**
     * 单次构建会话。执行结果中的文件在会话关闭前有效。
     */
    public interface Session extends AutoCloseable {
        /**
         * 查询本次执行使用的流水线协议版本。
         *
         * @return 最高支持版本，0 表示只支持仓库配方
         */
        public int schemaVersion();

        /** 只有显式声明上限的执行器能接收新额度。 */
        default BuildCapacity capacity() {
            return BuildCapacity.LEGACY;
        }

        /**
         * 判断执行工具是否已启用离线镜像归档。
         *
         * @return 能否领取离线镜像任务
         */
        public default boolean offlineImages() {
            return false;
        }

        /**
         * 提供本地授权摘要，旧 Worker 留空。
         *
         * @return 依赖源目录摘要
         */
        public default String dependencySourcesSha256() {
            return null;
        }

        /**
         * 识别本地 Worker 读取平台保存的依赖源副本的能力。
         *
         * @return 未声明时不下发受管依赖源
         */
        public default boolean dependencyCatalog() {
            return false;
        }

        /**
         * 声明新版全量依赖目录协议。只支持旧目录的执行器不领取新版策略。
         *
         * @return 是否支持默认源改址和预置源删除
         */
        public default boolean dependencyCatalogV2() {
            return false;
        }

        /**
         * 旧执行端默认不领取含离线 wheel 指令的任务。
         *
         * @return 是否具备 BuildKit 离线 Python 依赖准备能力
         */
        public default boolean pythonWheels() {
            return false;
        }

        /**
         * 本地执行端必须显式声明已启用 BuildKit 的 pnpm 依赖准备。
         *
         * @return 部署授权使用平台 npm 依赖源的修订清单
         */
        public default String buildkitPnpmRevisions() {
            return "";
        }

        /** Worker 是否支持执行独立脚本。 */
        public default boolean scriptTasks() {
            return false;
        }

        /** Worker 是否支持脚本节点之间传递文件。 */
        public default boolean scriptFileTransfers() {
            return false;
        }

        /** Worker 是否支持在脚本节点间传递结构化值。 */
        public default boolean scriptValueTransfers() {
            return false;
        }

        /**
         * 读取本次执行已进入的最新阶段。
         *
         * @return 阶段标识，尚无报告时为空
         */
        public default String currentPhase() {
            return null;
        }

        /**
         * 取出本次租约尚未消费的资源采样。
         *
         * @return 未采样或旧工具返回 null
         */
        default Resources currentResources() {
            return null;
        }

        /**
         * 取出本机 Python 执行进程的最新 CPU 和常驻内存读数。
         *
         * @return 未发布新读数或旧工具返回 null
         */
        default ProcessSample currentProcessSample() {
            return null;
        }

        /**
         * 执行已领取的构建任务。
         *
         * @param claim 任务及审批修订
         * @param access 本次源代码访问凭证
         * @return 执行报告，工具无法提供报告时为 null
         * @throws InterruptedException 等待构建时被中断
         */
        public Result execute(BuildClaimDto claim,
            GitRepositoryAccessDto access) throws InterruptedException;

        /**
         * 执行一次固定镜像缓存任务。
         *
         * @param image 本次预热任务以及领取时的全局资源策略
         * @return 校验得到的镜像标识或失败原因
         * @throws InterruptedException 等待执行时被中断
         */
        public BuildImageDto.Outcome prepareImage(BuildImageDto.Claim image) throws InterruptedException;

        /**
         * 从租约续期线程请求停止构建。
         */
        public void cancel();

        /**
         * 停止构建工具并释放单次执行资源。
         *
         * @throws IOException 清理执行资源失败
         * @throws InterruptedException 等待工具退出时被中断
         */
        @Override
        public void close() throws IOException, InterruptedException;
    }

    /**
     * 构建工具回传的阶段记录、镜像证据和输出文件。
     */
    public record Result(String recipeSha256,
        String failureStage,
        List<String> phaseTrace,
        String actualImageId,
        String actualImagePlatform,
        MultipartFile log,
        MultipartFile archive,
        MultipartFile artifact,
        boolean scriptSucceeded,
        MultipartFile valuesOutput) {
        public Result(String recipeSha256,
            String failureStage,
            List<String> phaseTrace,
            String actualImageId,
            String actualImagePlatform,
            MultipartFile log,
            MultipartFile archive,
            MultipartFile artifact,
            boolean scriptSucceeded) {
            this(recipeSha256,
                failureStage,
                phaseTrace,
                actualImageId,
                actualImagePlatform,
                log,
                archive,
                artifact,
                scriptSucceeded,
                null);
        }
    }
}
