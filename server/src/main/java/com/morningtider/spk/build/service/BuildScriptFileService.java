package com.morningtider.spk.build.service;

import com.morningtider.spk.build.dto.BuildScriptFilesDto;
import com.morningtider.spk.build.dto.BuildScriptFilesDto.Content;
import com.morningtider.spk.build.dto.BuildScriptFilesDto.Source;
import java.io.IOException;
import java.util.List;
import org.springframework.web.multipart.MultipartFile;

/**
 * 脚本任务的文件交接和租约内访问。
 */
public interface BuildScriptFileService {
    /** 在入队的事务内固定本次任务的文件交接设置。 */
    public void configure(String taskId, boolean output, List<Source> inputs);

    /** 返回执行端所需的输入名和输出设置。 */
    public BuildScriptFilesDto configuration(String taskId);

    /** 检查脚本节点声明和上传文件是否一致。 */
    public Content prepare(String taskId,
        boolean succeeded,
        MultipartFile file) throws IOException;

    /** 与任务成功状态在同一事务中保存输出。 */
    public void saveOutput(String taskId, Content output);

    /** 供管理员读取已成功的任务输出。 */
    public Content output(String taskId);

    /** 向持有当前任务租约的执行端提供已固定的输入。 */
    public Content input(String taskId, String leaseId, String name);
}
