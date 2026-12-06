package com.morningtider.spk.build.service;

import com.morningtider.spk.build.dto.BuildDependencyArchiveDto;

/**
 * 将按锁文件固定的依赖保存为可供构建步骤使用的离线归档。
 */
public interface BuildLockedDependencyService {
    /**
     * 准备 npm 离线内容缓存。
     *
     * @param lock package-lock.json 原始字节
     * @return 已验证的归档
     */
    public BuildDependencyArchiveDto npm(byte[] lock);

    /**
     * 从 uv.lock 准备目标 Linux 环境使用的 wheel。
     *
     * @param lock uv.lock 原始字节
     * @param platform 目标 Linux 架构
     * @param python 标准 CPython ABI，例如 cp314
     * @param sourceFallback 缺少匹配 wheel 时是否收录锁定的源码发行包
     * @return 已验证的依赖归档
     */
    public BuildDependencyArchiveDto uv(byte[] lock,
        String platform,
        String python,
        boolean sourceFallback);
}
