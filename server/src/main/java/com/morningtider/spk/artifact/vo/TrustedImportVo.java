package com.morningtider.spk.artifact.vo;

import com.morningtider.spk.artifact.dto.TrustedImportDto;
import com.morningtider.spk.artifact.dto.TrustedImportDto.Review;
import com.morningtider.spk.artifact.support.DsmTarget.Profile;
import java.util.List;

/**
 * 管理端展示原始来源之外的逐包审批凭据。
 */
public record TrustedImportVo(boolean enabled,
    boolean eligible,
    String reason,
    List<Profile> targets,
    Review current,
    List<Review> history) {
    /** 独立来源、散列和管理员明确选定的设备配置。 */
    public record Submit(String source,
        String sha256,
        String model,
        String arch,
        String firmware,
        boolean confirmed) {}

    /** 审核操作只引用已有报告，客户端不能更改申请内容。 */
    public record Decision(String reviewId, boolean confirmed) {}

    /** 组装不含服务器文件路径的响应。 */
    public static TrustedImportVo from(TrustedImportDto data) {
        return new TrustedImportVo(data.enabled(),
            data.eligible(),
            data.reason(),
            data.targets(),
            data.current(),
            data.history());
    }
}
