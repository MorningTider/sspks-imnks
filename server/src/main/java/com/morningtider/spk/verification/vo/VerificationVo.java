package com.morningtider.spk.verification.vo;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.verification.dto.VerificationDto;
import com.morningtider.spk.verification.dto.VerificationTemplateDto;
import java.util.List;

/**
 * 自动验收管理界面所需的项目设置和报告，不公开执行目录及模型交互记录。
 */
public final class VerificationVo {

    private VerificationVo() {}

    /** 模板摘要或完整修订，列表不包含策略正文。 */
    public record Template(String id,
        long revision,
        String name,
        String actor,
        long createdAt,
        String approvedBy,
        Long approvedAt,
        boolean composite,
        JsonNode policy) {
        /**
         * 映射模板及审批状态。
         *
         * @param value 模板修订
         * @return 界面数据
         */
        public static Template from(VerificationTemplateDto value) {
            return new Template(value.id(),
                value.revision(),
                value.name(),
                value.actor(),
                value.createdAt(),
                value.approvedBy(),
                value.approvedAt(),
                value.composite(),
                value.policy());
        }
    }

    /**
     * 项目验收总览。
     */
    public record Overview(long revision,
        JsonNode policy,
        VerificationDto.Artifact artifact,
        List<String> providers,
        List<Report> reports,
        boolean available,
        List<VerificationTemplateDto.History> history) {
        /**
         * 转换项目设置及最近报告。
         *
         * @param value 项目验收信息
         * @return 管理页总览
         */
        public static Overview from(VerificationDto.Overview value) {
            return new Overview(value.revision(),
                value.policy(),
                value.artifact(),
                value.providers(),
                value.reports().stream().map(Report::from).toList(),
                value.available(),
                value.history());
        }
    }

    /**
     * 验收任务与结果，预览结果没有关联流水线。
     */
    public record Report(String id,
        String artifactId,
        long createdAt,
        String runId,
        String status,
        String message,
        VerificationDto.Findings report,
        String aiStatus,
        long revision) {
        /**
         * 保留计划、证据、状态及诊断。
         *
         * @param value 验收报告
         * @return 管理页展示的报告
         */
        public static Report from(VerificationDto.Report value) {
            return new Report(value.id(),
                value.artifactId(),
                value.createdAt(),
                value.runId(),
                value.status(),
                value.message(),
                value.report(),
                value.aiStatus(),
                value.revision());
        }
    }
}
