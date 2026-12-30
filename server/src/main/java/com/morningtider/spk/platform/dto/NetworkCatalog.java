package com.morningtider.spk.platform.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * 管理员保存的网络授权清单。修订副本仅含无凭据的出口地址和有序备用清单。
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record NetworkCatalog(long revision,
    boolean managed,
    List<String> registries,
    List<Mirror> mirrors,
    List<Gateway> proxies) {
    /**
     * 镜像站主机、额外匿名认证域、下载域和有序备用标识。
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Mirror(String id,
        String host,
        String authHost,
        String cdnHost,
        List<String> fallbacks) {}

    /**
     * 无凭据的 HTTP 代理。
     */
    public record Gateway(String id, String url) {}
}
