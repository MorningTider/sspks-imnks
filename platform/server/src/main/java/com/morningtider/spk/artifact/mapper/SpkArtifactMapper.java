package com.morningtider.spk.artifact.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.artifact.entity.SpkArtifactDo;
import org.apache.ibatis.annotations.Mapper;

/**
 * SPK 安装包基础持久化接口。
 */
@Mapper
public interface SpkArtifactMapper extends BaseMapper<SpkArtifactDo> {}
