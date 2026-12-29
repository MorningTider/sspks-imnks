package com.morningtider.spk.platform.service;

import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.dto.GitFetchSettings;
import com.morningtider.spk.platform.dto.OperationalWarning;
import com.morningtider.spk.platform.dto.OperationsPolicy;
import com.morningtider.spk.platform.dto.PlatformSettingsDto;
import com.morningtider.spk.platform.dto.PolicyRevision;
import java.util.List;
import java.util.Set;

/**
 * 查询平台当前生效的部署设置。
 */
public interface PlatformSettingsService {
    /** 按当前策略和实时队列列出仍未恢复的问题。 */
    List<OperationalWarning> warnings();

    /** 不含敏感值的最近策略变更。 */
    List<PolicyRevision> revisions();

    /** 当前静态兼容性目标，不决定是否强制实机验证。 */
    String acceptanceFirmware();

    /**
     * 根据已启用 NAS 的本地清单为新项目推荐构建架构。
     *
     * @return 所有设备均匹配的构建架构，数据不全或架构不唯一时返回 null
     */
    String targetArchitecture();

    /** 新建静态校验节点可选的清单机型，缺测时不猜测。 */
    List<DsmTarget.Profile> targetProfiles();

    /** 查询既往修订。 */
    AutomationSettings history(long revision);

    /** 读取队列、重试、发布保护和构建环境。 */
    AutomationSettings automation();

    /**
     * 读取运行参数基线。
     *
     * @return 部署默认值及上限
     */
    OperationsPolicy operationLimits();

    /**
     * 读取当前运行参数。
     *
     * @return 修订覆盖部署基线后的实际值
     */
    OperationsPolicy operations();

    /** 保存经校验的自动化策略。 */
    void saveAutomation(AutomationSettings settings, String operator);

    /** 部署时锁定的套件清单。 */
    Set<String> lockedPackages();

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
