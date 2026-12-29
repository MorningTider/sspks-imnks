package com.morningtider.spk.verification.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.util.List;

/**
 * 通用验收的数据契约。可扩展的计划由同版执行端按封闭语法校验。
 */
public final class VerificationDto {

    private VerificationDto() {}

    /**
     * 可以预览或重跑的项目安装包。
     */
    public record Artifact(String id,
        String packageId,
        String version,
        String sha256) {}

    /**
     * 校验过的本地文件。路径由平台提供，不接受外部路径。
     */
    public record Target(Path file,
        String artifactId,
        String sha256,
        String packageId,
        String version) {}

    /**
     * 应用能力的分析依据。
     */
    public record Evidence(String kind, String source, String value) {}

    /**
     * 单项检查结果。
     */
    public record Check(String id, String status, String detail) {}

    /**
     * 隔离工具的版本化报告。
     */
    public record Findings(int schemaVersion,
        String packageId,
        String version,
        String sha256,
        String previousVersion,
        String scope,
        String status,
        String fingerprint,
        List<String> capabilities,
        List<Evidence> evidence,
        List<Check> checks,
        List<String> diagnostics,
        JsonNode plan) {}

    /**
     * 可见的报告摘要和隔离验收明细。
     */
    public record Report(String id,
        String artifactId,
        long createdAt,
        String runId,
        String status,
        String message,
        Findings report,
        String aiStatus,
        long revision) {}

    /**
     * 管理页摘要。
     */
    public record Overview(long revision,
        JsonNode policy,
        Artifact artifact,
        List<String> providers,
        List<Report> reports,
        boolean available,
        List<VerificationTemplateDto.History> history) {}
}
