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
     * 查询多个产物当前摘要在同一 DSM 固件上的最新实机验证结果。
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
