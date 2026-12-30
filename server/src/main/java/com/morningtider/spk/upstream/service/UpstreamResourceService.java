package com.morningtider.spk.upstream.service;

import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.upstream.dto.UpstreamResourceDto;
import com.morningtider.spk.upstream.dto.UpstreamResourceDto.Location;
import com.morningtider.spk.upstream.dto.UpstreamResourceDto.Type;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.exception.UpstreamException;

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

    /**
     * 立即检查自动跟踪资源并返回核验后的当前修订。
     *
     * @param id 资源标识
     * @param revision 页面读取的修订标识
     * @return 已验证的资源
     */
    UpstreamResourceDto refresh(String id, String revision);

    /**
     * 顺序检查已到期的正式发行资源，单项失败不影响其余资源。
     *
     * @param now 当前 Unix 毫秒
     */
    void checkDue(long now);

    /**
     * 在创建运行快照时锁定同一跟踪配置下最新的有效修订。
     *
     * @param step 流程定义中的节点
     * @return 固定了运行输入的节点
     */
    Step resolveFollowing(Step step);

    /** 将当前修订归档，保留旧流程已经绑定的配置。 */
    void archive(String id, String previous);

    /**
     * 仅当所有修订均无引用时删除资源配置，允许删除已归档资源。
     *
     * @param id 资源标识
     * @param revision 确认删除时的最新修订标识
     * @throws UpstreamException 资源不存在、修订过期或仍有引用
     */
    void delete(String id, String revision);

    /** 校验和复制节点选中的修订，旧节点保留已有输入语义。 */
    Step pin(Step step, Step previous);
}
