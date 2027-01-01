package com.morningtider.spk.platform.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.morningtider.spk.platform.dto.DependencySources.Ecosystem;
import com.morningtider.spk.platform.dto.DependencySources.Group;
import com.morningtider.spk.platform.dto.DependencySources.Repository;
import java.util.List;

/**
 * 管理员可选依赖源、当前优先级和部署授权变动提示。
 */
public record DependencyDirectoryDto(long revision,
    String catalog,
    List<Group> groups,
    List<Ecosystem> ecosystems,
    List<Repository> repositories,
    List<String> proxies,
    boolean requiresReview,
    List<Activity> activity,
    List<Repository> defaults) {
    /** 平台收到的单次构建统计，按提交时间倒序返回。 */
    public record Activity(long reportedAt,
        List<Transfer> transfers,
        String workerName) {}

    /** 只记录规范域名、授权标识及计数，禁止保存具体下载地址。 */
    public record Transfer(@JsonProperty(required = true) String origin,
        @JsonProperty(required = true) String source,
        @JsonProperty(required = true) String proxy,
        @JsonProperty(required = true) int requests,
        @JsonProperty(required = true) int successes,
        @JsonProperty(value = "transient", required = true)
        int transientFailures,
        @JsonProperty(required = true) long bytes,
        @JsonProperty(required = true) long elapsedMillis,
        @JsonProperty(required = true) boolean cooling,
        String ecosystem) {}
}
