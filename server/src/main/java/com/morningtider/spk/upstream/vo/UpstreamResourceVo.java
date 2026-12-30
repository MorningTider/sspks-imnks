package com.morningtider.spk.upstream.vo;

import com.morningtider.spk.upstream.dto.UpstreamResourceDto;
import com.morningtider.spk.upstream.dto.UpstreamResourceDto.Location;
import com.morningtider.spk.upstream.dto.UpstreamResourceDto.Tracking;
import com.morningtider.spk.upstream.dto.UpstreamResourceDto.Type;

/** 工作台中的资源及其当前修订。 */
public record UpstreamResourceVo(String id,
    String revisionId,
    int revision,
    String name,
    Type type,
    Location location,
    boolean archived,
    long updatedAt,
    Tracking tracking) {
    /** 转换为工作台可见的资源配置。 */
    public static UpstreamResourceVo from(UpstreamResourceDto resource) {
        return new UpstreamResourceVo(resource.id(),
            resource.revisionId(),
            resource.revision(),
            resource.name(),
            resource.type(),
            resource.location(),
            resource.archived(),
            resource.updatedAt(),
            resource.tracking());
    }

    /** 提交资源及编辑时使用的当前修订。 */
    public record Save(String previousRevisionId,
        String name,
        Type type,
        Location location) {}
}
