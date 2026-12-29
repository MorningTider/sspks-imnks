package com.morningtider.spk.verification.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.verification.dto.VerificationTemplateDto.Reference;
import com.morningtider.spk.verification.service.VerificationTemplateService;
import com.morningtider.spk.verification.vo.VerificationRequest.TemplateDraft;
import com.morningtider.spk.verification.vo.VerificationRequest.TemplateReference;
import com.morningtider.spk.verification.vo.VerificationVo.Template;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 提供管理员共享的验收模板。导入、编辑和回滚均需重新审批。
 */
@RestController
@RequestMapping("/api/admin/verification-templates")
public class VerificationTemplateController {

    @Resource
    private VerificationTemplateService templates;

    /**
     * 列出模板修订摘要。
     *
     * @return 版本及审批状态
     */
    @GetMapping
    public Result<List<Template>> list() {
        return ResultUtils.success(templates.list().stream().map(Template::from).toList());
    }

    /**
     * 获取待预览、引用或导出的模板内容。
     *
     * @param id 模板标识
     * @param revision 指定修订
     * @return 模板快照
     */
    @GetMapping("/{id}/{revision}")
    public Result<Template> read(@PathVariable String id,
        @PathVariable long revision) {
        return ResultUtils.success(Template.from(templates.read(id, revision)));
    }

    /**
     * 只接收精确版本，服务端核对每项审批并合并检查。
     *
     * @param sources 按执行顺序选择的模块
     * @return 需要重新审批的组合草稿
     */
    @PostMapping("/compose")
    public Result<JsonNode> compose(@RequestBody @Size(min = 1,
            max = 16) List<@Valid @NotNull TemplateReference> sources) {
        return ResultUtils.success(templates.compose(sources
                    .stream()
                    .map(row -> new Reference(row.id(), row.revision()))
                    .toList()));
    }

    /**
     * 创建模板，初始修订待审批。
     *
     * @param request 名称和声明式配置
     * @param principal 管理员身份
     * @return 新修订
     */
    @PostMapping
    public Result<Template> create(@Valid @RequestBody TemplateDraft request,
        Principal principal) {
        return ResultUtils.success(Template.from(templates.save(null,
                    request.revision(),
                    request.name(),
                    request.policy(),
                    principal.getName())));
    }

    /**
     * 基于模板最新修订追加草稿，不改动已有项目。
     *
     * @param id 模板标识
     * @param request 新内容及读取时的最新修订
     * @param principal 管理员身份
     * @return 新修订
     */
    @PutMapping("/{id}")
    public Result<Template> revise(@PathVariable String id,
        @Valid @RequestBody TemplateDraft request,
        Principal principal) {
        return ResultUtils.success(Template.from(templates.save(id,
                    request.revision(),
                    request.name(),
                    request.policy(),
                    principal.getName())));
    }

    /**
     * 审批指定的模板修订，允许项目固定引用。
     *
     * @param id 模板标识
     * @param revision 指定修订
     * @param principal 管理员身份
     * @return 审批后的模板
     */
    @PostMapping("/{id}/{revision}/approve")
    public Result<Template> approve(@PathVariable String id,
        @PathVariable long revision,
        Principal principal) {
        return ResultUtils.success(Template.from(templates.approve(id, revision, principal.getName())));
    }
}
