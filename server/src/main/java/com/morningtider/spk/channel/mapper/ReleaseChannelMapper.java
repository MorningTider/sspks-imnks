package com.morningtider.spk.channel.mapper;

import com.morningtider.spk.channel.entity.ReleaseSubscriptionDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 订阅的持久化和按制品、设备撤权。
 */
@Mapper
public interface ReleaseChannelMapper {
    /**
     * 查询一个套件的已分配订阅。
     *
     * @param packageId 套件标识
     * @return 已分配订阅，包含已暂停订阅
     */
    List<ReleaseSubscriptionDo> list(@Param("packageId") String packageId);

    /**
     * 按访问令牌摘要读取订阅。
     *
     * @param hash 令牌摘要
     * @return 令牌对应的订阅
     */
    ReleaseSubscriptionDo find(@Param("hash") String hash);

    /**
     * 写入管理员已预览的订阅。
     *
     * @param row 更新结果
     * @param prior 原修订，创建时为空
     * @return 变更行数
     */
    int save(@Param("row") ReleaseSubscriptionDo row,
        @Param("prior") String prior);

    /**
     * 撤销仍处于预览版本的订阅。
     *
     * @param row 待撤销版本
     * @return 变更行数
     */
    int revoke(ReleaseSubscriptionDo row);

    /**
     * 移除设备、重置连接或离开授权组时撤销失效的订阅。
     *
     * @param id 设备标识
     */
    void revokeDisconnected(@Param("id") String id);

    /**
     * 失去资格的当前制品应同步撤销订阅。
     *
     * @param id 被下架或撤回的制品标识
     */
    void revokeCurrent(@Param("id") String id);

    /**
     * 清除不再允许回退的制品引用。
     *
     * @param id 被下架或撤回的制品标识
     */
    void forgetPrevious(@Param("id") String id);
}
