package com.morningtider.spk.platform.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 管理镜像授权与加密凭证，禁止通过设置接口返回密文。
 */
@Mapper
public interface DependencyMirrorMapper {
    /** 服务内使用的持久化快照。 */
    record Binding(String origin, String ciphertext, String version) {
        @Override
        public String toString() {
            return origin;
        }
    }

    /** 读取登记的目标。 */
    List<Binding> bindings();

    /** 以版本标识校验修改，空标识只允许新增。 */
    int write(@Param("item") Binding item,
        @Param("clearToken") boolean clearToken,
        @Param("previous") String previous,
        @Param("operator") String operator,
        @Param("now") long now);

    /** 删除不再使用的目标。 */
    int remove(@Param("origin") String origin,
        @Param("previous") String previous);
}
