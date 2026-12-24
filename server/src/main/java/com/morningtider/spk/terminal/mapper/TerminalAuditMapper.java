package com.morningtider.spk.terminal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.terminal.entity.TerminalAuditDo;
import org.apache.ibatis.annotations.Mapper;

/** 读写终端会话的起止和结果。 */
@Mapper
public interface TerminalAuditMapper extends BaseMapper<TerminalAuditDo> {}
