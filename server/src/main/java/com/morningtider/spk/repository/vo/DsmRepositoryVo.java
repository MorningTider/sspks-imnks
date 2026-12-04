package com.morningtider.spk.repository.vo;

import java.util.List;

/**
 * DSM 套件源的原生响应。
 *
 * @param packages 与请求目标兼容的已发布套件
 */
public record DsmRepositoryVo(List<DsmPackageVo> packages) {}
