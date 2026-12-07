package com.morningtider.spk.ai.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 平台上维护的附加生成说明。 */
@Data
@TableName("spk_ai_skills")
public class AiSkillDo {

    @TableId
    private String name;

    private String instructions;
}
