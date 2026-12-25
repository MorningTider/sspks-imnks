package com.morningtider.spk.projectaccess.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Grant;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Member;
import com.morningtider.spk.projectaccess.exception.ProjectAccessErrorCode;
import com.morningtider.spk.projectaccess.exception.ProjectAccessException;
import com.morningtider.spk.projectaccess.service.ProjectAccessService;
import com.morningtider.spk.projectaccess.vo.ProjectAccessVo.Assignment;
import com.morningtider.spk.projectaccess.vo.ProjectAccessVo.Directory;
import com.morningtider.spk.projectaccess.vo.ProjectAccessVo.Permission;
import jakarta.annotation.Resource;
import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 全局管理员独占的成员配置入口。
 */
@RestController
@RequestMapping("/api/admin/member-access")
public class MemberAccessController {

    @Resource
    private ProjectAccessService access;

    /** 获取当前授权总览。 */
    @GetMapping
    public Result<Directory> directory(Principal actor) {
        return ResultUtils.success(access.directory(actor.getName()));
    }

    /** 分配唯一项目角色，传空撤销。 */
    @PutMapping("/projects/{id}")
    public Result<Void> assign(Principal actor,
        @PathVariable String id,
        @RequestBody Assignment request) {
        access.assign(actor.getName(),
            new Member(id, request.username(), request.role()));
        return ResultUtils.success(null);
    }

    /** 分别保存设备查看和终端操作权限。 */
    @PutMapping("/devices/{id}")
    public Result<Void> grant(Principal actor,
        @PathVariable String id,
        @RequestBody Permission request) {
        if (request.view() == null || request.terminal() == null) throw new ProjectAccessException(ProjectAccessErrorCode.INVALID);
        access.grant(actor.getName(),
            new Grant(id,
                request.username(),
                request.view(),
                request.terminal()),
            Boolean.TRUE.equals(request.confirmTerminal()));
        return ResultUtils.success(null);
    }
}
