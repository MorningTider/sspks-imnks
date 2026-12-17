package com.morningtider.spk.platform.mapper;

import com.morningtider.spk.platform.dto.OperationalWarning;
import com.morningtider.spk.platform.dto.PolicyRevision;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 读写单机运行策略。 */
@Mapper
public interface AutomationSettingsMapper {
    /** 实时查询仍有问题的项目。 */
    List<OperationalWarning> warnings(@Param("cutoff") long cutoff,
        @Param("failures") int failures);

    /** 返回管理员最后保存的配置。 */
    String current();

    /** 按编号查询历史配置。 */
    String history(@Param("revision") long revision);

    /** 最近五十次修订。 */
    List<PolicyRevision> revisions();

    /** 将管理员与修订绑定。 */
    void author(@Param("revision") long revision,
        @Param("operator") String operator);

    /** 写入不可变修订。 */
    int append(@Param("previous") long previous,
        @Param("settings") String settings);

    /** 原子替换整份配置。 */
    void save(@Param("settings") String settings);
}
