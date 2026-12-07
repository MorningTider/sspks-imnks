package com.morningtider.spk.ai.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.ai.entity.AiSkillDo;
import org.apache.ibatis.annotations.Mapper;

/** 保存用户的流水线补充 Skill。 */
@Mapper
public interface AiSkillMapper extends BaseMapper<AiSkillDo> {}
