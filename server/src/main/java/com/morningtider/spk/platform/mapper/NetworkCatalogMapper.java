package com.morningtider.spk.platform.mapper;

import com.morningtider.spk.platform.entity.NetworkCatalogDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 以全局单行和递增修订串行化网络授权变更。
 */
@Mapper
public interface NetworkCatalogMapper {
    /**
     * 查询持久化的完整清单。
     *
     * @return 未保存过时为空
     */
    NetworkCatalogDo current();

    /**
     * 保存前锁定当前版本，避免并发读取旧授权后互相覆盖。
     *
     * @param revision 预期的原修订
     * @return 锁定的行数
     */
    int lock(@Param("revision") long revision);

    /**
     * 在既有版本基础上提交新修订。
     *
     * @param row 已验证的下一修订
     * @param actor 当前管理员
     * @param updatedAt 保存时间戳
     * @return 更新行数
     */
    int save(@Param("row") NetworkCatalogDo row,
        @Param("actor") String actor,
        @Param("updatedAt") long updatedAt);
}
