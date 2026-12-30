package com.morningtider.spk.artifact.service;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkOriginInput;
import com.morningtider.spk.artifact.dto.SpkOriginSnapshot;
import com.morningtider.spk.artifact.dto.SpkSourcePolicy;
import java.util.List;
import java.util.Set;

/**
 * 以首次入库的服务端证据检查审批、发布和回退资格。
 */
public interface SpkSourceService {
    /**
     * 入库事务对新制品的处理方式，受限草稿只保留文件和来源记录。
     */
    enum Intake {
        REGULAR,
        RESTRICTED_DRAFT,
    }

    /**
     * 读取生效策略。
     *
     * @return 策略及其版本
     */
    SpkSourcePolicy current();

    /**
     * 校验并原子更新来源策略。
     *
     * @param policy 基于已读版本编辑的规则
     * @param actor 修改人
     * @return 新版本策略
     */
    SpkSourcePolicy save(SpkSourcePolicy policy, String actor);

    /**
     * 读取来源和重复提交记录。
     *
     * @param id 制品标识
     * @return 首次和最近的入库记录
     */
    List<SpkOriginSnapshot> history(String id);

    /**
     * 在制品写入事务中验证来源并追加记录。
     *
     * @param artifact 入库制品
     * @param input 服务端确认的来源
     * @param initial 是否为本次新建的制品
     * @return 当前策略允许的入库方式
     */
    Intake record(SpkArtifactDto artifact,
        SpkOriginInput input,
        boolean initial);

    /**
     * 对发布、审批和回退目标检查首次来源资格，复用旧包不产生新的授权。
     *
     * @param artifact 被检查的制品
     * @param runId 正在消费该制品的流水线运行，可为空
     */
    void requireAllowed(SpkArtifactDto artifact, String runId);

    /**
     * 自动发布及上游复用只认原始入库凭据。调用方另行校验文件和签名。
     *
     * @param artifact 需要自动处理的安装包
     */
    void requireOriginal(SpkArtifactDto artifact);

    /**
     * 仅在签发前核实首次入库来源，不能用于放行下载、审批或设备操作。
     *
     * @param artifact 待签发制品
     * @param runId 关联运行，没有时传空
     */
    void requireOriginAllowed(SpkArtifactDto artifact, String runId);

    /**
     * 限定来源的套件禁止由外部聚合目录替代。
     *
     * @return 套件标识集合
     */
    Set<String> reservedPackages();
}
