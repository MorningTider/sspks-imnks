package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.entity.GitCredentialDo;
import org.apache.ibatis.annotations.Mapper;

/**
 * 读写 Git 仓库的访问凭证及适用来源。
 */
@Mapper
public interface GitCredentialMapper extends BaseMapper<GitCredentialDo> {}
