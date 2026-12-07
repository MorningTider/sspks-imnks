package com.morningtider.spk.ai.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.ai.entity.AiProviderDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 读写 AI 服务配置。
 */
@Mapper
public interface AiProviderMapper extends BaseMapper<AiProviderDo> {
    /**
     * 读取服务和接口协议的同一份配置快照。
     *
     * @param name 服务名称
     * @return 当前服务配置
     */
    AiProviderDo findProvider(@Param("name") String name);

    /**
     * 按名称查询服务及协议。
     *
     * @return 服务配置列表
     */
    List<AiProviderDo> findProviders();

    /**
     * 保存服务使用的接口协议。
     *
     * @param name 服务名称
     * @param protocol 接口协议
     */
    void saveProtocol(@Param("name") String name,
        @Param("protocol") String protocol);

    /** 保存服务选中的模型列表。 */
    void saveModels(@Param("name") String name,
        @Param("modelIds") String modelIds);

    /** 从项目的供应商顺序中移除服务，保留调用记录。 */
    void removePolicyReferences(@Param("name") String name);

    /** 移除已没有供应商的项目策略。 */
    void clearEmptyPolicies();
}
