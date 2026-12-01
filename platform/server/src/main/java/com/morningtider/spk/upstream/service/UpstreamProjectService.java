package com.morningtider.spk.upstream.service;

import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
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
    UpstreamCandidateDto check(String id);
}
