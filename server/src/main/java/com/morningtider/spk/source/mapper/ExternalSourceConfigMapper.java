package com.morningtider.spk.source.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.source.entity.ExternalSourceConfigDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 读写管理员保存的套件源配置。
 */
@Mapper
public interface ExternalSourceConfigMapper
    extends BaseMapper<ExternalSourceConfigDo>
{
    record SourceRow(String id,
        String name,
        String url,
        String firmware,
        String status,
        int intervalMinutes,
        Long nextAt,
        Integer feedPriority,
        String model) {}

    /** 旧版没有目标记录，保持原有供源与导入语义。 */
    String model(@Param("id") String id);

    /** 保存单目标查询的机型，不改动管理员独立维护的目标矩阵。 */
    void saveModel(@Param("id") String id, @Param("model") String model);

    /** 联合读取来源和实时聚合规则，修订号随每次保存变化。 */
    record Feed(String id,
        String name,
        String url,
        String firmware,
        boolean enabled,
        int priority,
        String allowIds,
        String denyIds,
        boolean fallback,
        String revision,
        String adapterJson) {}

    /** 保存与本次聚合修订对应的解析设置。 */
    void saveAdapter(Feed feed);

    /** 查询单个源及已保存的规则，未配置时默认关闭。 */
    Feed feed(@Param("id") String id);

    /** 仅选择与当前群晖请求匹配的已启用来源。 */
    List<Feed> feeds(@Param("firmware") String firmware);

    /** 保存当前来源的公开目录规则。 */
    void saveFeed(Feed feed);

    /** 地址、凭证或固件改变时撤销原来的供源授权。 */
    void removeFeed(@Param("id") String id);

    long countPage(@Param("keyword") String keyword,
        @Param("status") String status);

    List<SourceRow> page(@Param("keyword") String keyword,
        @Param("status") String status,
        @Param("offset") long offset,
        @Param("limit") int limit);

    /**
     * 查询与指定套件源地址绑定的令牌密文。
     *
     * @param id 套件源标识
     * @param url 套件源地址
     * @return 令牌密文
     */
    String findToken(@Param("id") String id, @Param("url") String url);

    /**
     * 保存绑定到指定地址的令牌密文。
     *
     * @param id 套件源标识
     * @param url 套件源地址
     * @param ciphertext 令牌密文
     */
    void saveToken(@Param("id") String id,
        @Param("url") String url,
        @Param("ciphertext") String ciphertext);

    /**
     * 清除套件源绑定的令牌。
     *
     * @param id 套件源标识
     */
    void deleteToken(@Param("id") String id);

    /**
     * 读取该套件源的目标矩阵。
     *
     * @param id 套件源标识
     * @return 目标矩阵 JSON，可为空
     */
    String findMatrix(@Param("id") String id);

    /**
     * 持久化该套件源的目标矩阵。
     *
     * @param id 套件源标识
     * @param targetsJson 通过校验的目标矩阵 JSON
     */
    void saveMatrix(@Param("id") String id,
        @Param("targetsJson") String targetsJson);
}
