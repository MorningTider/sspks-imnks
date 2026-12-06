package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowNodeTemplateDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 保存和查询工作台节点库。
 */
@Mapper
public interface UpstreamWorkflowNodeTemplateMapper
    extends BaseMapper<UpstreamWorkflowNodeTemplateDo>
{
    /** 读取脚本节点和运行环境，兼容旧记录。 */
    public List<UpstreamWorkflowNodeTemplateDo> listWithRuntime();

    /**
     * 保存脚本节点的运行环境。
     *
     * @param id 节点标识
     * @param runtime 运行环境
     */
    public void saveRuntime(@Param("id") String id,
        @Param("runtime") String runtime);
}
