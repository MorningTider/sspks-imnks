package com.morningtider.spk.artifact.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.artifact.entity.SpkRuntimeCheckDo;
import org.apache.ibatis.annotations.Mapper;

/**
 * 保存与读取人工实机验证记录。
 */
@Mapper
public interface SpkRuntimeCheckMapper extends BaseMapper<SpkRuntimeCheckDo> {}
