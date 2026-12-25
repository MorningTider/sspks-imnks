package com.morningtider.spk.projectaccess.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Device;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Document;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Draft;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Project;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Review;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Submission;
import com.morningtider.spk.projectaccess.service.ProjectAccessService;
import com.morningtider.spk.projectaccess.vo.ProjectAccessVo.Space;
import jakarta.annotation.Resource;
import java.security.Principal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 仅开放当前登录成员的项目和设备投影，写入口只处理独立草稿。
 */
@RestController
@RequestMapping("/api/account")
public class ProjectSpaceController {

    @Resource
    private ProjectAccessService access;

    /** 列出成员项目。 */
    @GetMapping("/project-space")
    public Result<List<Project>> projects(Principal actor) {
        return ResultUtils.success(access.projects(actor.getName()));
    }

    /** 获取项目概要与草稿列表。 */
    @GetMapping("/project-space/{id}")
    public Result<Space> space(Principal actor, @PathVariable String id) {
        return ResultUtils.success(access.space(actor.getName(), id));
    }

    /** 新增待审的独立草稿。 */
    @PostMapping("/project-space/{id}/drafts")
    public Result<Draft> submit(Principal actor,
        @PathVariable String id,
        @RequestBody Submission request) {
        return ResultUtils.success(access.submit(actor.getName(), id, request));
    }

    /** 授权后读取草稿正文。 */
    @GetMapping("/project-space/{id}/drafts/{draftId}")
    public Result<Document> document(Principal actor,
        @PathVariable String id,
        @PathVariable String draftId) {
        return ResultUtils.success(access.document(actor.getName(), id, draftId));
    }

    /** 对指定草稿作出单次审核决定。 */
    @PostMapping("/project-space/{id}/drafts/{draftId}/review")
    public Result<Draft> review(Principal actor,
        @PathVariable String id,
        @PathVariable String draftId,
        @RequestBody Review request) {
        return ResultUtils.success(access.review(actor.getName(), id, draftId, request));
    }

    /** 独立的设备访问范围。 */
    @GetMapping("/device-space")
    public Result<List<Device>> devices(Principal actor) {
        return ResultUtils.success(access.devices(actor.getName()));
    }
}
