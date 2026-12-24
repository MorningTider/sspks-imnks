package com.morningtider.spk.channel.vo;

import com.morningtider.spk.channel.dto.ChannelUpdateDto;
import com.morningtider.spk.channel.dto.ChannelUpdateDto.Action;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * 批量更新某个套件的私有渠道。
 */
public record ReleaseChannelRequest(@NotNull @Pattern(regexp = "[a-zA-Z0-9_.-]{1,128}") String packageId,
    @NotNull Action action,
    @Pattern(regexp = "DEVELOPMENT|TEST|STABLE") String channel,
    @Pattern(regexp = "[a-zA-Z0-9_.-]{1,128}") String artifactId,
    @Size(max = 512)
    List<@NotNull @Pattern(regexp = "[a-zA-Z0-9_.-]{1,128}") String> deviceIds,
    @Size(max = 512) List<@NotNull @Size(min = 1, max = 128) String> groupNames,
    @Pattern(regexp = "[0-9a-f]{64}") String fingerprint) {
    /**
     * 空选择器归一化为未选择该类目标。
     *
     * @return 服务层操作请求
     */
    public ChannelUpdateDto input() {
        return new ChannelUpdateDto(packageId,
            action,
            channel,
            artifactId,
            deviceIds == null ? List.of() : deviceIds,
            groupNames == null ? List.of() : groupNames,
            fingerprint);
    }
}
