package com.morningtider.spk.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.auth.entity.AdminAccountDo;
import org.apache.ibatis.annotations.Mapper;

/**
 * 读写平台管理员账号。
 */
@Mapper
public interface AdminAccountMapper extends BaseMapper<AdminAccountDo> {}
