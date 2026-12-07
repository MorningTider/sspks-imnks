package com.morningtider.spk.repository.vo;

import com.morningtider.spk.repository.service.DsmAcceptanceSourceService.Selection;
import java.time.Instant;

/**
 * 验收地址的当前安装包、有效期和创建时返回的访问地址。
 */
public record DsmAcceptanceSourceVo(String artifactId,
    String version,
    Instant expiresAt,
    String url) {
    /**
     * 封装已有来源的状态或返回空值。
     */
    public static DsmAcceptanceSourceVo from(Selection selection) {
        return selection == null
            ? null
            : new DsmAcceptanceSourceVo(selection.artifactId(),
                  selection.version(),
                  selection.expiresAt(),
                  selection.url());
    }
}
