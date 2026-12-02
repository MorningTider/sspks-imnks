package com.morningtider.spk.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.auth.entity.AdminAccountDo;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

/**
 * 读写平台管理员账号。
 */
@Mapper
public interface AdminAccountMapper extends BaseMapper<AdminAccountDo> {
    /**
     * 原子占用首次注册资格。
     *
     * @return 插入的记录数
     */
    @Insert("INSERT INTO spk_admin_setup (id) VALUES (1)")
    int claimSetup();
}
