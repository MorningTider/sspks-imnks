package com.morningtider.spk.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.auth.entity.AccountAuditDo;
import org.apache.ibatis.annotations.Mapper;

/**
 * 账号审计记录的持久化接口。
 */
@Mapper
public interface AccountAuditMapper extends BaseMapper<AccountAuditDo> {}
