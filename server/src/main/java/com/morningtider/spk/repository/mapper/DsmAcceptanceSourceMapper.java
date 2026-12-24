package com.morningtider.spk.repository.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.repository.entity.DsmAcceptanceSourceDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 保存每个套件的限时验收来源。
 */
@Mapper
public interface DsmAcceptanceSourceMapper
    extends BaseMapper<DsmAcceptanceSourceDo>
{
    /**
     * 生成新地址，写入时复查产物仍可验收。
     *
     * @param source 新验收地址及产物
     * @return 替换成功时为一
     */
    int replaceSource(DsmAcceptanceSourceDo source);

    /**
     * 在原地址有效期内更新选中的安装包。
     *
     * @return 更新后的来源，地址已失效时返回空值
     */
    DsmAcceptanceSourceDo selectArtifact(@Param("packageId") String packageId,
        @Param("artifactId") String artifactId,
        @Param("now") long now);

    /**
     * 读取设备关联的有效记录，未指定设备时返回该套件的全部设备源。
     *
     * @param packageId 套件标识
     * @param deviceId 可选设备标识
     * @param now 当前毫秒时间戳
     * @return 当前生效的验收源
     */
    List<DsmAcceptanceSourceDo> activeForPackage(@Param("packageId") String packageId,
        @Param("deviceId") String deviceId,
        @Param("now") long now);

    /** 按令牌摘要查找仍与绑定设备一致的验收源。 */
    DsmAcceptanceSourceDo activeForToken(@Param("hash") String hash,
        @Param("now") long now);

    /** 写入时复核机型、固件和制品状态，签发地址时替换此设备的原令牌。 */
    int replaceDeviceSource(DsmAcceptanceSourceDo source);

    /** 原令牌未到期且绑定信息未改变时，切换到同一套件的其他版本。 */
    DsmAcceptanceSourceDo switchDeviceArtifact(@Param("source") DsmAcceptanceSourceDo source,
        @Param("now") long now);

    /** 按设备和套件撤销验收源。 */
    void revokeDevice(@Param("deviceId") String deviceId,
        @Param("packageId") String packageId);

    /** 删除、停用设备或重置了连接时撤销全部套件令牌。 */
    void revokeResetDevice(@Param("deviceId") String deviceId);

    /** 下架或撤回时撤销设备验收源，避免重新上架后恢复旧令牌。 */
    void revokeDeviceArtifact(@Param("id") String id);

    /** 下架或撤回时使旧版 DS920+ 的对应令牌同步失效。 */
    void revokeLegacyArtifact(@Param("id") String id);
}
