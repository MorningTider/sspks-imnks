package com.morningtider.spk.build.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 保存脚本任务已固定的值及其校验后的输出。
 */
@Mapper
public interface BuildScriptValuesMapper {
    /** 固定脚本任务的输入值和输出声明。 */
    public void configure(@Param("taskId") String taskId,
        @Param("spec") String spec);

    /** 读取任务固定的输入值和输出声明。 */
    public String specification(@Param("taskId") String taskId);

    /** 保存任务生成的输出对象。 */
    public void saveOutputs(@Param("taskId") String taskId,
        @Param("data") String data);

    /** 读取成功任务保存的输出对象。 */
    public String outputs(@Param("taskId") String taskId);
}
