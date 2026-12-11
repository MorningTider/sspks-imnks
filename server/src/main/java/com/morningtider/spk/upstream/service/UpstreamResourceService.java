package com.morningtider.spk.upstream.service;

import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.upstream.dto.UpstreamResourceDto;
import com.morningtider.spk.upstream.dto.UpstreamResourceDto.Location;
import com.morningtider.spk.upstream.dto.UpstreamResourceDto.Type;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;

/** 管理上游资源并将选定配置固定到流程节点中。 */
public interface UpstreamResourceService {
    /** 分页查询可用或归档的资源。 */
    ListPage<UpstreamResourceDto> page(String keyword,
        Type type,
        boolean archived,
        int page,
        int pageSize);

    /** 新建资源，或者在当前修订上追加新的配置修订。 */
    UpstreamResourceDto save(String id,
        String previous,
        String name,
        Type type,
        Location location);

    /** 将当前修订归档，保留旧流程已经绑定的配置。 */
    void archive(String id, String previous);

    /** 校验和复制节点选中的修订，旧节点保留已有输入语义。 */
    Step pin(Step step, Step previous);
}
