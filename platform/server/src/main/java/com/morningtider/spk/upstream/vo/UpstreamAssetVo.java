package com.morningtider.spk.upstream.vo;

import com.morningtider.spk.upstream.dto.UpstreamAssetDto;

/**
 * 管理端显示的正式发行版附件。
 */
public record UpstreamAssetVo(
    String name,
    long size,
    String digest,
    String downloadUrl
) {
    /**
     * 转换发行附件。
     *
     * @param asset 上游附件元数据
     * @return 管理端附件
     */
    public static UpstreamAssetVo from(UpstreamAssetDto asset) {
        return new UpstreamAssetVo(
            asset.name(),
            asset.size(),
            asset.digest(),
            asset.downloadUrl()
        );
    }
}
