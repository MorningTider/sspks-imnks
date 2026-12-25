package com.morningtider.spk.acceptance.service;

import com.morningtider.spk.acceptance.dto.AcceptanceTaskDto;
import java.util.List;

/**
 * 提供独立于工作流配置的管理员单次授权入口。
 */
public interface AcceptanceAdminService {
    /**
     * 查看任务与明细。
     *
     * @param runId 可选运行
     * @return 任务列表
     */
    List<AcceptanceTaskDto> recent(String runId);

    /**
     * 重新认证并确认目标和摘要。
     *
     * @param id 任务
     * @param actor 登录人
     * @param password 当次认证密码
     * @param revision 任务修订
     * @param host 待确认主机
     * @param sha256 待确认文件摘要
     * @return 排队任务
     */
    AcceptanceTaskDto authorize(String id,
        String actor,
        String password,
        Long revision,
        String host,
        String sha256);

    /**
     * 撤销整批设备的后续变更授权。
     *
     * @param id 其中一个任务
     * @return 最新状态
     */
    AcceptanceTaskDto stop(String id);
}
