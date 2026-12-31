package com.morningtider.spk.platform.vo;

import com.morningtider.spk.platform.component.DependencyFileVerifier.Report;
import com.morningtider.spk.platform.dto.DependencySources;
import com.morningtider.spk.platform.dto.ResourceFetchSettings.WorkerRoutes;
import java.util.List;

/**
 * 后台验证的管理员视图和独立的执行端领取视图。管理接口不返回租约。
 */
public final class DependencyVerificationVo {

    private DependencyVerificationVo() {}

    /**
     * 验证尚未完成时 report 为空。
     */
    public record Status(String id, Report report) {}

    /** 只有发布探测能力的空闲 HTTP Worker 可以被选择。 */
    public record History(List<String> workers, List<Recent> jobs) {}

    /** 单个出口最近的有效任务。仅向发起人返回。 */
    public record Recent(String id,
        String ecosystem,
        String source,
        String proxy,
        String worker,
        long startedAt,
        Report report,
        boolean waiting,
        String resolvedProxy) {}

    /** Worker 领取的单出口探测授权，不包含私仓凭据、代理地址或任意下载 URL。 */
    public record Claim(String id,
        String leaseId,
        String ecosystem,
        WorkerRoutes network,
        DependencySources dependencySources,
        int fileSeconds) {}
}
