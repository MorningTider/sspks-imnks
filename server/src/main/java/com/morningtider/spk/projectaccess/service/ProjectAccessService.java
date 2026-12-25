package com.morningtider.spk.projectaccess.service;

import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Device;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Document;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Draft;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Grant;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Member;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Project;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Review;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Submission;
import com.morningtider.spk.projectaccess.vo.ProjectAccessVo.Directory;
import com.morningtider.spk.projectaccess.vo.ProjectAccessVo.Space;
import java.util.List;

/**
 * 每次访问均通过登录人重新确认角色，不能授予平台管理员。
 */
public interface ProjectAccessService {
    /** 读取全局管理员授权总览。 */
    Directory directory(String actor);

    /** 角色为空时撤销项目授权。 */
    void assign(String actor, Member member);

    /** 清单权限和终端权限独立。 */
    void grant(String actor, Grant grant, boolean confirmed);

    /** 仅列出当前成员已获授权的项目。 */
    List<Project> projects(String actor);

    /** 获取项目运行和草稿摘要。 */
    Space space(String actor, String id);

    /** 以当前修订为基线创建只读声明。 */
    Draft submit(String actor, String id, Submission request);

    /** 由提交人、审核人或管理员读取声明。 */
    Document document(String actor, String id, String draftId);

    /** 按当前项目修订和内容摘要审核，审核不改变活动工作流。 */
    Draft review(String actor, String id, String draftId, Review request);

    /** 只返回已授权的设备及可见属性。 */
    List<Device> devices(String actor);
}
