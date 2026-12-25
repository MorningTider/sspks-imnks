package com.morningtider.spk.projectaccess.vo;

import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Draft;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Grant;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Member;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Project;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Run;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Target;
import java.util.List;

/**
 * 成员空间专用响应，不复用含凭据标识的全局工作台响应。
 */
public final class ProjectAccessVo {

    private ProjectAccessVo() {}

    /** 全局管理员的成员与设备授权总览。 */
    public record Directory(List<String> accounts,
        List<Project> projects,
        List<Target> devices,
        List<Member> members,
        List<Grant> grants) {}

    /** 当前账号单个项目的只读摘要。 */
    public record Space(Project project, List<Run> runs, List<Draft> drafts) {}

    /** 角色留空表示撤销。 */
    public record Assignment(String username, String role) {}

    /** 两项权限均为否表示撤销。 */
    public record Permission(String username,
        Boolean view,
        Boolean terminal,
        Boolean confirmTerminal) {}
}
