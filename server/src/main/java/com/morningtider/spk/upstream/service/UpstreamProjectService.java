package com.morningtider.spk.upstream.service;

import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamFailureDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.mapper.UpstreamProjectMapper.ScheduleRow;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * 保存、读取和修改上游项目配置。
 */
public interface UpstreamProjectService {
    /**
     * 删除项目配置、调度和工作流，可同时清除项目构建历史。
     *
     * @param id 项目标识
     * @param purgeHistory 是否删除构建任务和配方修订
     */
    void delete(String id, boolean purgeHistory);
    /**
     * 查询已保存的项目配置。
     *
     * @return 按名称排列的项目
     */
    List<UpstreamProjectDto> list();

    /**
     * 按标识读取单个项目的完整配置，供流水线固定输入和核对修订。
     *
     * @param id 项目标识
     * @return 当前项目配置
     */
    UpstreamProjectDto read(String id);

    /** 分页读取项目的定时入口。 */
    ListPage<ScheduleRow> schedules(int page,
        int size,
        String keyword,
        String status,
        String projectId,
        boolean platformEnabled,
        String platformZone,
        Long platformNext);

    /** 分页查询上游或独立项目。 */
    ListPage<UpstreamProjectDto> page(int page,
        int size,
        String keyword,
        String source,
        String policy,
        String kind);

    /**
     * 保存上游项目配置。
     *
     * @param id 已有项目标识，新建时为空
     * @param draft 待保存的配置
     * @return 保存后的项目
     */
    UpstreamProjectDto save(String id, UpstreamProjectDto draft);

    /**
     * 预览项目配置对应的版本，不保存检测结果。
     *
     * @param draft 仓库地址、版本来源及凭证引用
     * @return 版本候选
     */
    UpstreamCandidateDto preview(UpstreamProjectDto draft);

    /**
     * 使用已保存的配置查询上游候选。
     *
     * @param id 项目标识
     * @return 当前候选及固定提交
     */
    default UpstreamCheckDto check(String id) {
        return check(id, () -> true);
    }

    /**
     * 在写入观察记录前确认查询仍然有效，避免旧结果覆盖新版本。
     *
     * @param id 项目标识
     * @param current 在观察事务内检查调度是否仍有效
     * @return 当前候选或标记为已被更新检查取代的结果
     */
    UpstreamCheckDto check(String id, BooleanSupplier current);

    /**
     * 读取当前配置最近一次成功检测。
     *
     * @param id 项目标识
     * @return 最近检测结果，无匹配记录时返回空
     */
    UpstreamCheckDto latestCheck(String id);

    /**
     * 查询项目最近的失败记录。
     *
     * @param id 项目标识
     * @return 按时间倒序排列的最近失败
     */
    List<UpstreamFailureDto> recentFailures(String id);
}
