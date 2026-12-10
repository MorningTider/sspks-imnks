package com.morningtider.spk.platform.service;

import com.morningtider.spk.platform.dto.GitFetchSettings;
import com.morningtider.spk.platform.dto.PlatformSettingsDto;

/**
 * 查询平台当前生效的部署设置。
 */
public interface PlatformSettingsService {
    /**
     * 获取套件源地址、存储目录和上传限制。
     *
     * @return 当前部署设置
     */
    PlatformSettingsDto settings();

    /** 读取新任务使用的源码拉取策略。 */
    GitFetchSettings gitFetch();

    /** 保存管理员提交的源码拉取策略。 */
    void saveGitFetch(GitFetchSettings settings);
}
