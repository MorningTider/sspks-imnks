package com.morningtider.spk.build.mapper;

import com.morningtider.spk.build.entity.ToolchainCacheDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 仅存储校验通过的工具链版本和镜像摘要。
 */
@Mapper
public interface ToolchainCacheMapper {
    /** 读取当前来源下相同声明和架构的工具链。 */
    ToolchainCacheDo find(@Param("scope") String scope,
        @Param("requirements") String requirements);

    /** 最早验证的条目优先刷新。 */
    List<ToolchainCacheDo> all();

    /** 只允许新的验证结果替换旧记录。 */
    void save(ToolchainCacheDo row);

    /** 验证失败时只撤销本次读取的结果。 */
    void invalidate(ToolchainCacheDo row);

    /** 限制离线目录总条数。 */
    void trim();
}
