package com.morningtider.spk.upstream.service;

import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamFailureDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import java.util.List;

/**
 * 保存、读取和修改上游项目配置。
 */
public interface UpstreamProjectService {
    /**
     * 查询已保存的项目配置。
     *
     * @return 按名称排列的项目
     */
    List<UpstreamProjectDto> list();

    /**
     * 保存上游项目配置。
     *
     * @param id 已有项目标识，新建时为空
     * @param draft 待保存的配置
     * @return 保存后的项目
     */
    UpstreamProjectDto save(String id, UpstreamProjectDto draft);

    /**
     * 使用已保存的配置查询上游候选。
     *
     * @param id 项目标识
     * @return 当前候选及固定提交
     */
    UpstreamCheckDto check(String id);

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
