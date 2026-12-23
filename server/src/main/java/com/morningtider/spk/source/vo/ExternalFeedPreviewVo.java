package com.morningtider.spk.source.vo;

import com.morningtider.spk.source.dto.ExternalFeedResultDto;
import java.util.List;

/** 群晖实时聚合诊断，不返回第三方链接和查询参数。 */
public record ExternalFeedPreviewVo(List<Source> sources, List<Entry> entries) {
    /** 来源读取结果和合并计数。 */
    public record Source(String id,
        String name,
        int priority,
        String outcome,
        String message,
        Long fetchedAt,
        int total,
        int valid,
        int offered) {}

    /** 最终选中的直连包及其卡片信息。 */
    public record Entry(String sourceId,
        String sourceName,
        String packageId,
        String version,
        String name,
        String byline) {}

    /** 输出同一次请求的来源状态及选包结果。 */
    public static ExternalFeedPreviewVo from(ExternalFeedResultDto result) {
        return new ExternalFeedPreviewVo(result
                .sources()
                .stream()
                .map(s ->
                    new Source(s.id(),
                        s.name(),
                        s.priority(),
                        s.outcome(),
                        s.message(),
                        s.fetchedAt(),
                        s.total(),
                        s.valid(),
                        s.offered()))
                .toList(),
            result
                .selections()
                .stream()
                .map(s ->
                    new Entry(s.sourceId(),
                        s.sourceName(),
                        s.item().packageId(),
                        s.item().version(),
                        s.item().original().path("dname").asText(""),
                        s.item().original().path("maintainer").asText("")))
                .toList());
    }
}
