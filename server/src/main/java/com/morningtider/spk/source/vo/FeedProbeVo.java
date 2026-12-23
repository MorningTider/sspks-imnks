package com.morningtider.spk.source.vo;

import com.morningtider.spk.source.dto.FeedProbeDto;
import java.util.List;
import java.util.Map;

/** 适配器调试响应，省略原始响应正文和链接参数。 */
public record FeedProbeVo(int total,
    int accepted,
    int elapsedMillis,
    List<String> inputFields,
    List<String> examples,
    Map<String, Integer> rejected) {
    /** 转换本次诊断的安全摘要。 */
    public static FeedProbeVo from(FeedProbeDto probe) {
        return new FeedProbeVo(probe.total(),
            probe.accepted(),
            probe.elapsedMillis(),
            probe.inputFields(),
            probe.examples(),
            probe.rejected());
    }
}
