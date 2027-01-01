package com.morningtider.spk.upstream.component;

import com.morningtider.spk.acceptance.service.AcceptanceService;
import com.morningtider.spk.artifact.component.SpkReleaseDependencies;
import com.morningtider.spk.artifact.component.SpkReleaseEvidence;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.platform.mapper.DeliveryHealthMapper;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Approval;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalDecision;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.ReleaseTrackingMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper.PublicationReceipt;
import com.morningtider.spk.verification.service.VerificationService;
import jakarta.annotation.Resource;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** 同批制品必须全部满足当前发布条件。任意一项失败即撤销本次事务。 */
@Component
public class WorkflowPublication {

    @Resource
    private DeliveryHealthMapper delivery;

    @Resource
    private ReleaseTrackingMapper releases;

    @Resource
    private SpkReleaseEvidence evidence;

    @Resource
    private VerificationService verification;

    @Resource
    private WorkflowMatrix matrix;

    @Resource
    private AcceptanceService acceptance;

    @Resource
    private SpkReleaseDependencies releaseDependencies;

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
        return publish(runId, ids, approvals, List.of());
    }

    /**
     * 按运行快照复核实机验收和审批，放行与发布在同一事务中完成。
     *
     * @param runId 运行标识
     * @param ids 待发布的制品标识
     * @param approvals 关联的审批规则
     * @param gates 本次运行要求的自动验收
     * @return 阻塞原因，成功时为空
     */
    public String publish(String runId,
        List<String> ids,
        List<Approval> approvals,
        List<DeviceGate> gates) {
        return publish(runId, null, ids, approvals, gates);
    }

    /**
     * 发布和回执一并提交。进程中断后仅复核原提交结果，不因重复请求重新上架。
     *
     * @param runId 运行标识
     * @param nodeId 不可变流程中的发布节点
     * @param ids 待发布制品
     * @param approvals 本次审批要求
     * @param gates 实机验收要求
     * @return 失败原因，成功时为空
     */
    public String publish(String runId,
        String nodeId,
        List<String> ids,
        List<Approval> approvals,
        List<DeviceGate> gates) {
        if (ids.isEmpty() ||
            approvals.isEmpty() ||
            ids.stream().distinct().count() != ids.size()) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_STATE);
        }
        if (nodeId != null) {
            List<PublicationReceipt> committed = runs.receipts(runId, nodeId);
            if (!committed.isEmpty()) return confirm(committed, ids, Map.of());
        }
        for (String id : ids) {
            String problem = releaseDependencies.prepare(packages.find(id, false),
                runId);
            if (problem != null) return problem;
        }
        Map<String, SpkFileVerification> files = new HashMap<>();
        for (String id : ids) files.put(id, packages.verifyForRelease(id));
        return transactions.execute(status -> {
            if (nodeId != null) {
                List<PublicationReceipt> committed = runs.receipts(runId,
                    nodeId);
                if (!committed.isEmpty()) return confirm(committed, ids, files);
            }
            if (delivery.blocked(runId)) return "上游候选版本等待复核，已暂停发布。";
            if (runs.cancellation(runId) != null) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CANCEL_CONFLICT);
            }
            if (releases.stale(runId)) return "已撤版或上游内容已变更，原运行不能继续发布。";
            verification.requireEvidence(runId, ids);
            if (releases.reissued(runId)) {
                for (String id : ids) {
                    if (!evidence.runtimePassed(packages.find(id, false), runId)) return "同名重发需要本次制品通过归档、启动、升级和重启验证，暂不发布。";
                }
            }
            matrix.authorize(runId, ids, true);
            requireEvidence(runId, gates);
            for (String id : ids) {
                String failure = publishOne(runId, files.get(id), approvals);
                if (failure != null) {
                    status.setRollbackOnly();
                    return failure;
                }
            }
            if (nodeId != null) {
                for (String id : ids)
                    runs.receipt(runId, nodeId, id, files.get(id).sha256());
            }
            return null;
        });
    }

    private String confirm(List<PublicationReceipt> committed,
        List<String> ids,
        Map<String, SpkFileVerification> verified) {
        if (ids.size() != committed.size() ||
            committed
                .stream()
                .anyMatch(item -> !item.active() || !ids.contains(item.artifactId()))) {
            return "已有发布回执，制品集合、状态或摘要已变化，请人工复核。未重复上架。";
        }
        for (PublicationReceipt receipt : committed) {
            SpkFileVerification file = verified.get(receipt.artifactId());
            if (file == null) file = packages.verifyFile(receipt.artifactId());
            if (!receipt.sha256().equalsIgnoreCase(file.sha256())) return "已有发布回执，文件摘要已变化，请人工复核。";
        }
        return null;
    }

    /**
     * 自动、人工审批以及发布均须校验对应运行和策略下的新鲜证据。
     *
     * @param runId 运行标识
     * @param gates 必须通过的实机验收节点
     */
    public void requireEvidence(String runId, List<DeviceGate> gates) {
        for (DeviceGate gate : gates) {
            acceptance.requirePassed(runId,
                gate.nodeId(),
                gate.artifactId(),
                gate.policy());
        }
    }

    /** 一项与本次制品绑定的实机验收要求。 */
    public record DeviceGate(String nodeId, String artifactId, String policy) {}

    private String publishOne(String runId,
        SpkFileVerification file,
        List<Approval> approvals) {
        SpkArtifactDto item = packages.find(file.id(), false);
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
        return packages.publishReviewed(file, "upstream-workflow", runId)
            ? null
            : "套件版本未递增、架构存在冲突或审批状态已变更。";
    }
}
