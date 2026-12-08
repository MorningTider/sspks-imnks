package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.entity.WorkflowNotificationConnectionDo;
import org.apache.ibatis.annotations.Mapper;

/** 保存流水线通知配置。 */
@Mapper
public interface WorkflowNotificationConnectionMapper
    extends BaseMapper<WorkflowNotificationConnectionDo> {}
