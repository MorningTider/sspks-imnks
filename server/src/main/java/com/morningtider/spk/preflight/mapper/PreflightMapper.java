package com.morningtider.spk.preflight.mapper;

import com.morningtider.spk.preflight.entity.PreflightPolicyDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 保存单次只读预检，限制每台设备保留的历史数量。 */
@Mapper
public interface PreflightMapper {
    /** 获取入库时的组包策略。 */
    PreflightPolicyDo originalPolicy(@Param("id") String id);
    /** 读取当时审批的构建归档和工作流命名输入。 */
    List<String> buildInputs(@Param("revision") String revision);
    /** 按设备标识保存脱敏报告，同时确认配置和快照未更改。 */
    int save(@Param("id") String id,
        @Param("revision") long revision,
        @Param("json") String json);
    /** 清除超过保留上限的预检报告。 */
    void prune(@Param("id") String id);
    /** 获取设备最近的检查报告，由新到旧。 */
    List<String> recent(@Param("id") String id);
}
