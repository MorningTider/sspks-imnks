package com.morningtider.spk.build.service.impl;

import com.morningtider.spk.artifact.component.PublicationTargets;
import com.morningtider.spk.build.mapper.BuildAutomationMapper;
import com.morningtider.spk.platform.service.PlatformEventService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 在同一事务内撤销自动任务和既有任务的自动发布资格。
 */
@Component
public class BuildAutomationRevocation {

    @Resource
    private BuildAutomationMapper automation;

    @Resource
    private PublicationTargets targets;

    @Resource
    private PlatformEventService events;

    /**
     * 暂停项目的自动构建与发布，已领取的任务仍可回传草稿。
     *
     * @param project 项目标识
     */
    @Transactional
    public void pause(String project) {
        boolean enabled = automation.pauseProject(project) > 0;
        targets.saveBuild(project, null);
        revokeTasks(project);
        if (enabled) {
            events.record("UPSTREAM", project, "AUTO_BUILD_PAUSED", null);
        }
    }

    /**
     * 取消旧的自动排队任务，并将已产生的构建交由人工处理。
     *
     * @param project 项目标识
     */
    @Transactional
    public void revokeTasks(String project) {
        automation.supersedeQueued(project, null);
        automation.revokeAutomaticTasks(project);
    }
}
