package com.morningtider.spk.artifact.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.artifact.dto.BindingDetail;
import com.morningtider.spk.artifact.dto.ManagedAcceptance;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.TrustedBindingDto;
import java.util.List;

/**
 * 管理已安装模板的参数。项目和脚本不能选择生效版本。
 */
public interface TrustedBindingService {
    /**
     * @return 全部绑定和可管理项的版本
     */
    List<TrustedBindingDto> list();

    /**
     * 读取可编辑的字段与对应参数。
     *
     * @param id 套件标识
     * @param revision 留空读取最新修订
     * @return 指定版本及历史
     */
    BindingDetail read(String id, Long revision);

    /**
     * 追加待审批修订。
     *
     * @param id 套件标识
     * @param revision 客户端读取的最新版本
     * @param values 完整参数
     * @param actor 当前管理员
     * @return 最新修订
     */
    BindingDetail save(String id, long revision, JsonNode values, String actor);

    /**
     * 审批指定版本。
     *
     * @param id 套件标识
     * @param revision 待审批版本
     * @param actor 当前管理员
     * @return 最新修订
     */
    BindingDetail approve(String id, long revision, String actor);

    /**
     * 复制历史已批准参数为新草稿。
     *
     * @param id 套件标识
     * @param from 历史修订
     * @param revision 最新修订
     * @param actor 当前管理员
     * @return 新草稿
     */
    BindingDetail restore(String id, long from, long revision, String actor);

    /**
     * @return 已批准的执行快照。没有迁入规则时为空
     */
    ManagedAcceptance snapshot();

    /**
     * 记录任务取用的检查参数。
     *
     * @param task 任务标识
     * @return 下发的配置与修订
     */
    ManagedAcceptance claim(String task);

    /**
     * 修改过验收参数的候选必须在当前修订下重新验证。
     *
     * @param candidate 待发布的制品
     * @param rule 当前受信修订
     */
    void requireEvidence(SpkArtifactDto candidate, ManagedAcceptance.Rule rule);

    /**
     * 回传时核对实际包所需的检查仍有效。
     *
     * @param task 任务标识
     * @param id 从安装包读取的套件标识
     */
    void verifyClaim(String task, String id);
}
