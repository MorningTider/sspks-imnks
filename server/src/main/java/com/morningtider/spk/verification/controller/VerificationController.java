package com.morningtider.spk.verification.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.verification.dto.VerificationTemplateDto.Reference;
import com.morningtider.spk.verification.service.VerificationService;
import com.morningtider.spk.verification.service.VerificationTemplateService;
import com.morningtider.spk.verification.vo.VerificationRequest;
import com.morningtider.spk.verification.vo.VerificationVo.Overview;
import com.morningtider.spk.verification.vo.VerificationVo.Report;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员在项目内查看分析依据、配置检查条件、预览或重新验收已有安装包。
 */
@RestController
@RequestMapping("/api/admin/upstream/projects/{projectId}/auto-acceptance")
public class VerificationController {

    @Resource
    private VerificationService verification;

    @Resource
    private VerificationTemplateService templates;

    /**
     * 读取指定项目的历史快照，载入草稿仍需显式保存才能生效。
     *
     * @param projectId 项目标识
     * @param revision 历史修订
     * @return 当时生效的完整配置
     */
    @GetMapping("/revisions/{revision}")
    public Result<JsonNode> snapshot(@PathVariable String projectId,
        @PathVariable long revision) {
        return ResultUtils.success(templates.snapshot(projectId, revision));
    }

    /**
     * 查询生效策略及验收历史。
     *
     * @param projectId 项目标识
     * @return 项目验收总览
     */
    @GetMapping
    public Result<Overview> read(@PathVariable String projectId) {
        return ResultUtils.success(Overview.from(verification.read(projectId)));
    }

    /**
     * 校验并保存配置，下一次执行验收时自动应用。
     *
     * @param projectId 项目标识
     * @param request 原修订和新策略
     * @param principal 当前管理员
     * @return 生效策略及验收历史
     */
    @PutMapping
    public Result<Overview> save(@PathVariable String projectId,
        @Valid @RequestBody VerificationRequest.Save request,
        Principal principal) {
        return ResultUtils.success(Overview.from(verification.save(projectId,
                    request.revision(),
                    request.policy(),
                    principal.getName(),
                    request.template() == null
                        ? null
                        : new Reference(request.template().id(),
                              request.template().revision()))));
    }

    /**
     * 使用待保存策略静态预览项目验收项。
     *
     * @param projectId 项目标识
     * @param request 关联的安装包和草稿
     * @return 预览及分析依据
     */
    @PostMapping("/preview")
    public Result<Report> preview(@PathVariable String projectId,
        @Valid @RequestBody VerificationRequest.Preview request) {
        return ResultUtils.success(Report.from(verification.preview(projectId,
                    request.revision(),
                    request.policy(),
                    request.artifactId())));
    }

    /**
     * 重跑已关联的安装包，不能触发审批和发布。
     *
     * @param projectId 项目标识
     * @param request 项目策略修订和安装包
     * @param principal 当前管理员
     * @return 任务状态，可通过项目总览查询
     */
    @PostMapping("/run")
    public Result<Report> run(@PathVariable String projectId,
        @Valid @RequestBody VerificationRequest.Run request,
        Principal principal) {
        return ResultUtils.success(Report.from(verification.run(projectId,
                    request.revision(),
                    request.artifactId(),
                    principal.getName())));
    }
}
