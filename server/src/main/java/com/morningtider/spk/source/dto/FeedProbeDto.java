package com.morningtider.spk.source.dto;

import java.util.List;
import java.util.Map;

/** 单次测试的结果，仅含公开样例和被过滤条目的统计。 */
public record FeedProbeDto(int total,
    int accepted,
    int elapsedMillis,
    List<String> inputFields,
    List<String> examples,
    Map<String, Integer> rejected) {}
