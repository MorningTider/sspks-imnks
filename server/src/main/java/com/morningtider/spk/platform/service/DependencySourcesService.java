package com.morningtider.spk.platform.service;

import com.morningtider.spk.platform.dto.DependencyDirectoryDto;
import com.morningtider.spk.platform.dto.DependencySources;

/**
 * 管理自动构建的依赖下载源。
 */
public interface DependencySourcesService {
    /**
     * 查询有序策略及部署允许的选项。
     *
     * @return 可选项和当前策略
     */
    DependencyDirectoryDto read();

    /**
     * 以页面读取的修订和授权目录为前提更新路由。
     *
     * @param policy 管理员选择的依赖源
     * @param actor 管理员名称
     * @return 更新后的设置
     */
    DependencyDirectoryDto save(DependencySources policy, String actor);

    /**
     * 冻结本次领取的来源。未设置覆盖时沿用官方源。
     *
     * @return 已配置的分组或空
     */
    DependencySources snapshot();

    /**
     * 检查 Worker 是否认识已配置的依赖源。
     *
     * @param catalog Worker 授权目录摘要
     * @return 两端部署授权一致或未启用新策略
     */
    boolean compatible(String catalog);
}
