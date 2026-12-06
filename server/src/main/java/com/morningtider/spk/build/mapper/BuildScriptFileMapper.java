package com.morningtider.spk.build.mapper;

import com.morningtider.spk.build.dto.BuildScriptFilesDto.Content;
import com.morningtider.spk.build.dto.BuildScriptFilesDto.Source;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 保存脚本任务文件配置与产物。
 */
@Mapper
public interface BuildScriptFileMapper {
    /** 保存任务是否输出文件。 */
    public void configure(@Param("taskId") String taskId,
        @Param("output") boolean output);

    /** 保存一组已固定来源的输入。 */
    public void saveInputs(@Param("taskId") String taskId,
        @Param("inputs") List<Source> inputs);

    /** 查询输出设置，旧任务无此配置。 */
    public Boolean outputRequired(@Param("taskId") String taskId);

    /** 读取可供 Worker 使用的输入名。 */
    public List<String> inputNames(@Param("taskId") String taskId);

    /** 保存任务输出的文件及摘要。 */
    public void saveOutput(@Param("taskId") String taskId,
        @Param("content") Content content);

    /** 读取已完成任务保存的文件。 */
    public Content output(@Param("taskId") String taskId);

    /** 验证租约并读取该任务已配置的一个输入。 */
    public Content input(@Param("taskId") String taskId,
        @Param("lease") String lease,
        @Param("name") String name,
        @Param("now") long now);
}
