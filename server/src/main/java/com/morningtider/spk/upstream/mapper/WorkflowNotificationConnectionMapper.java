package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.entity.WorkflowNotificationConnectionDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 保存流水线通知配置。 */
@Mapper
public interface WorkflowNotificationConnectionMapper
    extends BaseMapper<WorkflowNotificationConnectionDo>
{
    /** 查询预设收件人。 */
    String recipient(@Param("id") String id);

    /** 保存预设收件人。 */
    void saveRecipient(@Param("id") String id,
        @Param("recipient") String recipient);
}
