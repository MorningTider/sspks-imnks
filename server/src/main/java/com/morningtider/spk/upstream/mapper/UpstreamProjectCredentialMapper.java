package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.entity.UpstreamProjectCredentialDo;
import org.apache.ibatis.annotations.Mapper;

/**
 * 读写上游项目绑定的 Git 凭证。
 */
@Mapper
public interface UpstreamProjectCredentialMapper
    extends BaseMapper<UpstreamProjectCredentialDo> {}
