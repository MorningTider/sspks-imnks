package com.morningtider.spk.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.auth.entity.AdminAccountDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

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
    int claimSetup();

    /**
     * 查询账号保存的角色。
     *
     * @param username 登录名
     * @return 账号角色
     */
    String findRole(@Param("username") String username);

    /**
     * 保存新注册账号的角色。
     *
     * @param username 登录名
     * @param role 账号角色
     * @return 插入的记录数
     */
    // prettier-ignore
    int insertRole(@Param("username") String username
            , @Param("role") String role);
}
