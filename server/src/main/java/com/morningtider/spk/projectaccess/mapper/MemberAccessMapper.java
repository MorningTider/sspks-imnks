package com.morningtider.spk.projectaccess.mapper;

import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Draft;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Grant;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Member;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Project;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Run;
import com.morningtider.spk.projectaccess.entity.MemberDraftDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 项目、设备成员与草稿的权限限定查询。
 */
@Mapper
public interface MemberAccessMapper {
    /** 只允许给已登记的普通账号分配角色。 */
    List<String> accounts();

    /** 对已删除账号返回空，不授予管理员权限。 */
    String account(@Param("actor") String actor);

    /** 仅选择满足权限条件的项目，未传项目时列出全部可见项目。 */
    List<Project> projects(@Param("actor") String actor,
        @Param("id") String id);

    /** 授权总览。 */
    List<Member> members();

    /** 首次授予时纳管项目，撤销后保留标记。 */
    int manage(@Param("id") String id);

    /** 更新项目唯一角色。 */
    int assign(Member member);

    /** 撤销项目授权。 */
    int withdraw(Member member);

    /** 列出管理员可见的全部授权或当前成员自己的设备授权。 */
    List<Grant> grants(@Param("actor") String actor);

    /** 设备会话每次读写时复核权限、受信设备和环境。 */
    boolean terminal(@Param("actor") String actor, @Param("id") String id);

    /** 绑定设备授权到已确认的测试主机指纹。 */
    int grant(@Param("g") Grant grant,
        @Param("fingerprint") String fingerprint);

    /** 按账号撤销，设备配置变化时撤销所有成员。 */
    int revoke(@Param("actor") String actor, @Param("id") String id);

    /** 仅概要，不含日志和原始步骤。 */
    List<Run> runs(@Param("id") String id);

    /** 项目内限定草稿。 */
    List<Draft> drafts(@Param("id") String id,
        @Param("draftId") String draftId);

    /** 只读指定项目的草稿。 */
    MemberDraftDo body(@Param("id") String id,
        @Param("draftId") String draftId);

    /** 提交不可变声明。 */
    int submit(MemberDraftDo submission);

    /** 按目标、修订、草稿和摘要原子决定。 */
    int review(@Param("draft") Draft draft);

    /** 指派审批链接与列表使用同一套成员检查。 */
    boolean canReviewAssigned(@Param("actor") String actor,
        @Param("id") String id,
        @Param("revision") String revision);
}
