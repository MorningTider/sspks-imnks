package com.morningtider.spk.build.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.build.entity.BuildTaskDo;
import org.apache.ibatis.annotations.Mapper;

/**
 * 读写构建任务。
 */
@Mapper
public interface BuildTaskMapper extends BaseMapper<BuildTaskDo> {}
