package com.morningtider.spk.source.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.source.entity.ExternalSourceConfigDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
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
        Long nextAt) {}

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
