package com.morningtider.spk.build.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.build.entity.BuildImageDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 镜像缓存队列的原子状态操作。
 */
@Mapper
public interface BuildImageMapper extends BaseMapper<BuildImageDo> {
    /**
     * 读取最近的缓存任务，并显示已过期租约的状态。
     *
     * @param now 当前 Unix 毫秒
     * @return 最近的缓存任务
     */
    List<BuildImageDo> recent(@Param("now") long now);

    /**
     * 新建任务或将结束的任务重新排队。
     *
     * @param id 新任务标识
     * @param image 镜像固定引用
     * @param now 当前 Unix 毫秒
     */
    int enqueue(@Param("id") String id,
        @Param("image") String image,
        @Param("now") long now);

    /** 只允许新任务和已结束后重新排队的任务变更架构。 */
    void saveTarget(@Param("id") String id, @Param("platform") String platform);

    /** 根据镜像任务标识确认目前排队的目标。 */
    String target(@Param("id") String id);

    /**
     * 结束租约过期的缓存任务。
     *
     * @param now 当前 Unix 毫秒
     */
    void expire(@Param("now") long now);

    /**
     * 在镜像缓存槽位空闲时取得排队最久的任务。
     *
     * @return 可领取的任务，队列为空或已有任务运行时为空
     */
    BuildImageDo next(@Param("offlineImages") boolean offlineImages,
        @Param("platform") String platform);

    /**
     * 不修改已过期的租约，按当前时间预估单个镜像预热槽位的可用性。
     *
     * @param offlineImages 节点能否读取离线镜像
     * @param platform 目标架构
     * @param now 当前 Unix 毫秒
     * @return 当前可领取的镜像，没有时为空
     */
    BuildImageDo peek(@Param("offlineImages") boolean offlineImages,
        @Param("platform") String platform,
        @Param("now") long now);

    /**
     * 将已失效但尚无执行端领取的预热请求归档。
     *
     * @param id 预热请求标识
     * @param now 调度时间
     * @param failure 归档缺失或仓库已停用
     * @return 更新行数
     */
    int rejectQueued(@Param("id") String id,
        @Param("now") long now,
        @Param("failure") String failure);

    /**
     * 为已选中的任务保存执行租约。
     *
     * @param id 任务标识
     * @param lease 执行租约
     * @param until 租约到期时间
     * @param now 当前 Unix 毫秒
     * @return 修改行数
     */
    int claim(@Param("id") String id,
        @Param("lease") String lease,
        @Param("until") long until,
        @Param("now") long now);

    /**
     * 结束匹配有效租约的缓存任务。
     *
     * @param id 任务标识
     * @param lease 执行租约
     * @param actual 实际镜像标识，可为空
     * @param failure 失败原因，可为空
     * @param now 当前 Unix 毫秒
     * @return 修改行数
     */
    int finish(@Param("id") String id,
        @Param("lease") String lease,
        @Param("actual") String actual,
        @Param("failure") String failure,
        @Param("now") long now);
}
