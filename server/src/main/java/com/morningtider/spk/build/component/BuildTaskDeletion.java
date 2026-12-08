package com.morningtider.spk.build.component;

import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildTaskMapper;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

/**
 * 在调用方事务中移除已结束构建任务及其附属记录。
 */
@Component
public class BuildTaskDeletion {

    @Resource
    private BuildTaskMapper buildTaskMapper;

    /**
     * 清除已经删除项目的构建历史。
     *
     * @param projectId 已删除的项目
     */
    public void deleteProjectHistory(String projectId) {
        for (String id : buildTaskMapper.findProjectHistoryIds(projectId)) {
            deleteFinished(id, true);
        }
    }

    /**
     * 清除任务、脚本和执行记录。
     *
     * @param id 任务标识
     * @param retainArtifact 是否保留安装包并允许移除其任务记录
     */
    public void deleteFinished(String id, boolean retainArtifact) {
        if (buildTaskMapper.deleteFinished(id, retainArtifact) != 1) {
            if (buildTaskMapper.selectById(id) == null) {
                throw new BuildException(BuildErrorCode.BUILD_TASK_NOT_FOUND);
            }
            throw new BuildException(BuildErrorCode.BUILD_DELETE_INELIGIBLE);
        }
        buildTaskMapper.deleteFailure(id);
        buildTaskMapper.deleteLogs(id);
        buildTaskMapper.deletePhases(id);
        buildTaskMapper.deleteHeartbeat(id);
        buildTaskMapper.deleteImageEvidence(id);
        buildTaskMapper.deleteAutomationRun(id);
        buildTaskMapper.deleteRepairs(id);
    }
}
