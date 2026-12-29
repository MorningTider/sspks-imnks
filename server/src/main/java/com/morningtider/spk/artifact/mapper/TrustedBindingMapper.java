package com.morningtider.spk.artifact.mapper;

import com.morningtider.spk.artifact.dto.BindingDetail.History;
import com.morningtider.spk.artifact.entity.TrustedBindingRevisionDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 受信参数修订。只追加内容，审批一次，已批准的版本不可被覆盖。
 */
@Mapper
public interface TrustedBindingMapper {
    /**
     * @return 所有套件最后一次审批的参数
     */
    List<TrustedBindingRevisionDo> active();

    /**
     * 查询套件的审批历史。
     *
     * @param id 套件标识
     * @return 最新在前的修订摘要
     */
    List<History> history(@Param("id") String id);

    /**
     * 取得指定版本。
     *
     * @param id 套件标识
     * @param revision 指定修订
     * @return 参数快照
     */
    TrustedBindingRevisionDo find(@Param("id") String id,
        @Param("revision") long revision);

    /**
     * 仅在刚好衔接最新修订时写入。
     *
     * @param row 新修订
     * @return 写入数量
     */
    int append(@Param("row") TrustedBindingRevisionDo row);

    /**
     * 审批仍然处于最新位置的草稿。
     *
     * @param id 套件标识
     * @param revision 目标修订
     * @param actor 操作者
     * @param now 审批时间
     * @return 写入数量
     */
    int approve(@Param("id") String id,
        @Param("revision") long revision,
        @Param("actor") String actor,
        @Param("now") long now);

    /**
     * 固定本次租约的规则版本。任务重新领取时替换原记录。
     *
     * @param task 任务编号
     * @param id 套件标识
     * @param revision 实际下发版本
     */
    void pin(@Param("task") String task,
        @Param("id") String id,
        @Param("revision") long revision);

    /**
     * 核对同一制品是否通过当前版本的附加验收。
     *
     * @param artifact 目标制品
     * @param id 套件标识
     * @param sha256 制品内容摘要
     * @param revision 已审批修订
     * @param built 是否允许使用构建时已执行的附加检查
     * @return 是否已有有效凭据
     */
    boolean verified(@Param("artifact") String artifact,
        @Param("id") String id,
        @Param("sha256") String sha256,
        @Param("revision") long revision,
        @Param("built") boolean built);

    /**
     * 取得本次领取的规则版本。
     *
     * @param task 任务编号
     * @param id 套件标识
     * @return 未领取时为空
     */
    Long pinned(@Param("task") String task, @Param("id") String id);
}
