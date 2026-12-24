package com.morningtider.spk.upstream.component;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Approval;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalDecision;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** 同批制品必须全部满足当前发布条件。任意一项失败即撤销本次事务。 */
@Component
public class WorkflowPublication {

    @Resource
    private SpkSourceService sourcePolicy;

    @Resource
    private PackageStore packages;

    @Resource
    private UpstreamWorkflowApproval rules;

    @Resource
    private TransactionTemplate transactions;

    @Resource
    private UpstreamWorkflowRunMapper runs;

    /**
     * 在同一事务内复核并发布一组制品。
     *
     * @param runId 运行标识
     * @param ids 本次发布的制品标识
     * @param approvals 与制品关联的审批规则
     * @return 阻塞原因，成功时返回空值
     */
    public String publish(String runId,
        List<String> ids,
        List<Approval> approvals) {
        if (ids.isEmpty() || approvals.isEmpty()) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_STATE);
        }
        return transactions.execute(status -> {
            if (runs.cancellation(runId) != null) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CANCEL_CONFLICT);
            }
            for (String id : ids) {
                String failure = publishOne(runId, id, approvals);
                if (failure != null) {
                    status.setRollbackOnly();
                    return failure;
                }
            }
            return null;
        });
    }

    private String publishOne(String runId,
        String id,
        List<Approval> approvals) {
        SpkArtifactDto item = packages.find(id, false);
        sourcePolicy.requireAllowed(item, runId);
        for (Approval approval : approvals) {
            ApprovalDecision check = rules.verifyRules(approval, item);
            if (check == null) return "所需实机验证记录已失效。";
            if (!check.approved()) return check.note();
        }
        boolean published = "PUBLISHED".equals(item.getState());
        if (!published && !"APPROVED".equals(item.getState())) return "制品审批状态已变更，请重新审批。";
        if (!published &&
            packages.automaticPublicationPaused(item.getPackageId())) return "该套件已暂停自动发布。";
        return packages.publishReviewed(packages.verifyFile(id),
            "upstream-workflow")
            ? null
            : "套件版本未递增、架构存在冲突或审批状态已变更。";
    }
}
