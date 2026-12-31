package com.morningtider.spk.upstream.mapper;

import com.morningtider.spk.upstream.entity.RecipeGrantDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 管理已发布版本的目标项目与 Git 组织授权。
 */
@Mapper
public interface RecipeGrantMapper {
    /**
     * 读取来源项目发出的授权，以及指向本项目的有效授权。
     *
     * @param project 当前项目标识
     * @param organization HTTPS 地址与精确组织路径
     * @return 签发和接收的授权列表
     */
    List<RecipeGrantDo> list(@Param("project") String project,
        @Param("organization") String organization);
    /**
     * 取不可变的单条授权。
     *
     * @param id 记录标识
     * @return 授权记录，失效时为空
     */
    RecipeGrantDo read(@Param("id") String id);
    /**
     * 同范围同版本的重复请求不会替换授权标识。
     *
     * @param grant 不可变的版本授权
     * @return 新增条数
     */
    int add(RecipeGrantDo grant);
    /**
     * 仅限从来源项目撤销。
     *
     * @param project 当前项目标识
     * @param id 记录标识
     * @return 撤销条数
     */
    int revoke(@Param("project") String project, @Param("id") String id);
}
