package com.morningtider.spk.repository.vo;

import java.util.List;

/**
 * DSM 套件源的原生响应。
 *
 * @param packages 与请求目标兼容的本地套件及实时直连条目
 */
public record DsmRepositoryVo(List<Entry> packages) {
    /** 本地发布包和原样转出的第三方包都以套件标识和版本为索引。 */
    public interface Entry {
        String packageId();
        String version();
    }
}
