package com.morningtider.spk.build.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.build.dto.BuildScriptValuesDto;
import java.io.IOException;
import org.springframework.web.multipart.MultipartFile;

/**
 * 固定脚本的类型化输入，并检查任务输出。
 */
public interface BuildScriptValuesService {
    /** 保存已固定的输入值和输出声明。 */
    public void configure(String taskId, BuildScriptValuesDto values);

    /** 读取脚本任务固定的执行值。 */
    public BuildScriptValuesDto configuration(String taskId);

    /** 校验脚本输出的 JSON 对象与声明是否一致。 */
    public String prepare(String taskId,
        boolean succeeded,
        MultipartFile values) throws IOException;

    /** 在任务成功事务内保存已验证的 JSON 输出。 */
    public void saveOutputs(String taskId, String outputs);

    /** 读取成功任务的输出。 */
    public JsonNode outputs(String taskId);
}
