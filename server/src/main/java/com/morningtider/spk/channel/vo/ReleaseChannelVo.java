package com.morningtider.spk.channel.vo;

import com.morningtider.spk.channel.dto.ChannelPlanDto;
import java.util.List;

/**
 * 管理员可见的供源变更，不包含订阅令牌摘要或设备凭据。
 */
public record ReleaseChannelVo(String fingerprint,
    boolean canApply,
    List<Change> devices) {
    /** 可见的制品、回退版本与操作时间。 */
    public record Pin(String deviceId,
        String deviceName,
        String groupName,
        String channel,
        String artifactId,
        String version,
        String sha256,
        boolean paused,
        String previousVersion,
        long updatedAt,
        String actor,
        String policy,
        int failureThreshold,
        String certificateSha256,
        String lastAction,
        ChannelPlanDto.Guard guard) {
        /**
         * 转换单份订阅，未分配时留空。
         *
         * @param item 订阅状态
         * @return 供源信息
         */
        public static Pin from(ChannelPlanDto.Pin item) {
            return item == null
                ? null
                : new Pin(item.deviceId(),
                      item.deviceName(),
                      item.groupName(),
                      item.channel(),
                      item.artifactId(),
                      item.version(),
                      item.sha256(),
                      item.paused(),
                      item.previousVersion(),
                      item.updatedAt(),
                      item.actor(),
                      item.policy(),
                      item.failureThreshold(),
                      item.certificateSha256(),
                      item.lastAction(),
                      item.guard());
        }
    }

    /** 设备变更。地址仅新签发或轮换时返回。 */
    public record Change(String deviceId,
        String deviceName,
        String groupName,
        Pin before,
        Pin after,
        String problem,
        String url) {}

    /**
     * 转换批量操作结果。
     *
     * @param plan 更新前后对照
     * @return 各目标的变更
     */
    public static ReleaseChannelVo from(ChannelPlanDto plan) {
        return new ReleaseChannelVo(plan.fingerprint(),
            plan.canApply(),
            plan
                .devices()
                .stream()
                .map(item ->
                    new Change(item.deviceId(),
                        item.deviceName(),
                        item.groupName(),
                        Pin.from(item.before()),
                        Pin.from(item.after()),
                        item.problem(),
                        item.url()))
                .toList());
    }
}
