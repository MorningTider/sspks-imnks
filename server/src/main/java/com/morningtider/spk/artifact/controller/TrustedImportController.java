package com.morningtider.spk.artifact.controller;

import com.morningtider.spk.artifact.dto.TrustedImportDto.Request;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.TrustedImportService;
import com.morningtider.spk.artifact.vo.TrustedImportVo;
import com.morningtider.spk.artifact.vo.TrustedImportVo.Decision;
import com.morningtider.spk.artifact.vo.TrustedImportVo.Submit;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 可信导入使用工作台现有管理员会话和写请求保护。
 */
@RestController
@RequestMapping("/api/admin/packages/{id}/trusted-import")
public class TrustedImportController {

    @Resource
    private TrustedImportService imports;

    /** 查询当前资格和最近核验结果。 */
    @GetMapping
    public Result<TrustedImportVo> read(@PathVariable String id) {
        return ResultUtils.success(TrustedImportVo.from(imports.read(id)));
    }

    /** 核验独立来源和文件，提交隔离验收。 */
    @PostMapping("/verify")
    public Result<TrustedImportVo> verify(@PathVariable String id,
        @RequestBody Submit body,
        Principal actor) {
        Request input = new Request(body.source(),
            body.sha256(),
            body.model(),
            body.arch(),
            body.firmware(),
            body.confirmed());
        return ResultUtils.success(TrustedImportVo.from(imports.verify(id, input, actor.getName())));
    }

    /** 确认最新通过的验收记录，不自动签名或发布。 */
    @PostMapping("/approve")
    public Result<TrustedImportVo> approve(@PathVariable String id,
        @RequestBody Decision body,
        Principal actor) {
        return ResultUtils.success(TrustedImportVo.from(imports.approve(id, confirmed(body), actor.getName())));
    }

    /** 撤销指定的来源授权，已发布制品须先下架。 */
    @PostMapping("/revoke")
    public Result<TrustedImportVo> revoke(@PathVariable String id,
        @RequestBody Decision body,
        Principal actor) {
        return ResultUtils.success(TrustedImportVo.from(imports.revoke(id, confirmed(body), actor.getName())));
    }

    private String confirmed(Decision body) {
        if (!body.confirmed() ||
            body.reviewId() == null ||
            body.reviewId().isBlank()) {
            throw new ArtifactException(ArtifactErrorCode.TRUSTED_IMPORT_INPUT);
        }
        return body.reviewId();
    }
}
