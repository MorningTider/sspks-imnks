package com.morningtider.spk.artifact.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.artifact.entity.SpkRuntimeCheckDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 保存与读取人工实机验证记录。
 */
@Mapper
public interface SpkRuntimeCheckMapper extends BaseMapper<SpkRuntimeCheckDo> {
    /**
     * 返回最新的人工实机验证及其可选设备快照。
     *
     * @param id 安装包标识
     * @return 最多五十条记录
     */
    List<SpkRuntimeCheckDo> recent(@Param("id") String id);

    /**
     * 写入本次实机验证对应的设备采样证据。
     *
     * @param check 本次验收记录及其设备信息
     * @return 插入行数
     */
    int insertTarget(SpkRuntimeCheckDo check);

    /**
     * 查询旧版审批使用的实机结果。仅按固件配置的规则不能代替指定设备的验收。
     *
     * @param ids 当前审批页的安装包标识
     * @param firmware DS920+ 的目标 DSM 固件
     * @return 有匹配记录的产物和结果
     */
    List<LatestResult> latestResults(@Param("ids") List<String> ids,
        @Param("firmware") String firmware);

    /**
     * 已匹配产物摘要与固件的审批页实机结果。
     */
    record LatestResult(String artifactId, String result) {}
}
