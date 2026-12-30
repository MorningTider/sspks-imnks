package com.morningtider.spk.artifact.service;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkSourcePolicy;
import com.morningtider.spk.artifact.dto.TrustedImportDto;
import com.morningtider.spk.artifact.dto.TrustedImportDto.Request;

/**
 * 单独审查管理员直接上传的包，不生成构建证据。
 */
public interface TrustedImportService {
    /** 读取目标、最近的验收和授权记录。 */
    TrustedImportDto read(String id);

    /** 提交一份隔离验收，数据库写锁不跨越工具执行。 */
    TrustedImportDto verify(String id, Request input, String actor);

    /** 复核最新报告、当前文件和来源策略，单独授权后仍需正常签发和审批。 */
    TrustedImportDto approve(String id, String reviewId, String actor);

    /** 撤销该次申请授予的来源资格。 */
    TrustedImportDto revoke(String id, String reviewId, String actor);

    /** 只判断此制品是否具有当前策略下的逐包授权，不能用于流水线回传。 */
    boolean authorized(SpkArtifactDto item, SpkSourcePolicy policy);
}
