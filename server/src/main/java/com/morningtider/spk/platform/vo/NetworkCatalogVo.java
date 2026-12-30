package com.morningtider.spk.platform.vo;

import com.morningtider.spk.platform.dto.NetworkCatalog;
import com.morningtider.spk.platform.dto.NetworkCatalog.Gateway;
import com.morningtider.spk.platform.dto.NetworkCatalog.Mirror;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/**
 * 管理端网络清单和保存时的修订前提。
 */
public record NetworkCatalogVo(@NotNull Long revision,
    @NotNull Boolean managed,
    List<String> registries,
    List<Mirror> mirrors,
    List<Gateway> proxies) {
    /**
     * 返回当前可维护的网络清单。
     *
     * @param catalog 当前授权
     * @return 管理端视图
     */
    public static NetworkCatalogVo from(NetworkCatalog catalog) {
        return new NetworkCatalogVo(catalog.revision(),
            catalog.managed(),
            catalog.registries(),
            catalog.mirrors(),
            catalog.proxies());
    }

    /**
     * 获取管理员提交的完整快照。
     *
     * @return 待校验的授权
     */
    public NetworkCatalog catalog() {
        return new NetworkCatalog(revision,
            managed,
            registries,
            mirrors,
            proxies);
    }
}
