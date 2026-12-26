package com.morningtider.spk.verification.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * 一次项目验收，关联冻结的策略修订及真实文件摘要。
 */
@Getter
@Setter
@TableName("spk_verification_reports")
public class VerificationReportDo {

    @TableId(type = IdType.INPUT)
    private String id;

    private String projectId;
    private String runId;
    private String artifactId;
    private String sha256;
    private long revision;
    private String actor;
    private long createdAt;
    private String status;
    private String message;
    private String aiStatus;
    private String reportJson;
    private String fingerprint;
    private String generatedChecks;
}
