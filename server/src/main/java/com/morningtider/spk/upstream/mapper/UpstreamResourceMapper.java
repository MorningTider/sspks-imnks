package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.entity.UpstreamResourceDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 查询和维护共享资源修订。 */
@Mapper
public interface UpstreamResourceMapper extends BaseMapper<UpstreamResourceDo> {
    /** 查询到期的活动资源，每轮只取一批。 */
    List<UpstreamResourceDo> due(@Param("before") long before);

    /** 仅跟进此修订所属的连续跟踪序列，不能跨越停用或来源变更。 */
    UpstreamResourceDo followed(@Param("id") String id,
        @Param("revision") String revision);

    /** 记录已核验修订的检查时间和安全错误提示。 */
    void recordCheck(@Param("revision") String revision,
        @Param("series") String series,
        @Param("checked") long checked,
        @Param("error") String error);

    /** 读取资源的最新修订。 */
    UpstreamResourceDo latest(@Param("id") String id);

    /**
     * 当前修订匹配且所有修订均无绑定时，删除此资源的全部配置。
     *
     * @param id 资源标识
     * @param revision 期望的最新修订标识
     * @return 删除的修订数
     */
    // prettier-ignore
    int deleteIfUnused(@Param("id") String id
            , @Param("revision") String revision);

    /** 统计符合筛选条件的资源。 */
    long countCurrent(@Param("keyword") String keyword,
        @Param("type") String type,
        @Param("archived") boolean archived);

    /** 分页查询符合条件的资源。 */
    List<UpstreamResourceDo> current(@Param("keyword") String keyword,
        @Param("type") String type,
        @Param("archived") boolean archived,
        @Param("offset") long offset,
        @Param("limit") int limit);
}
