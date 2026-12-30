package com.morningtider.spk.artifact.dto;

import com.morningtider.spk.artifact.support.DsmTarget.Profile;
import com.morningtider.spk.verification.dto.VerificationDto.Check;
import java.util.List;

/**
 * 单个制品的可信导入记录，历史申请不能替代最新凭据。
 */
public record TrustedImportDto(boolean enabled,
    boolean eligible,
    String reason,
    List<Profile> targets,
    Review current,
    List<Review> history) {
    /** 仅由管理员提交的独立证据和声明的目标，绝不接收验收结果。 */
    public record Request(String source,
        String sha256,
        String model,
        String arch,
        String firmware,
        boolean confirmed) {}

    /** 一次核验与后续人工操作的只读视图。 */
    public record Review(String id,
        String source,
        String sha256,
        String model,
        String arch,
        String firmware,
        String actor,
        long createdAt,
        String status,
        String message,
        String reviewer,
        Long reviewedAt,
        String revokedBy,
        Long revokedAt,
        String scope,
        List<Check> checks) {}
}
