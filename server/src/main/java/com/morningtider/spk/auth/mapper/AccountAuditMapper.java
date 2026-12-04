package com.morningtider.spk.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.auth.entity.AccountAuditDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;

/**
 * 账号审计记录的持久化接口。
 */
@Mapper
public interface AccountAuditMapper extends BaseMapper<AccountAuditDo> {
    /**
     * 查询最近的账号审计记录。
     *
     * @return 最多 100 条记录，按发生时间倒序
     */
    List<AccountAuditDo> listRecent();
}
