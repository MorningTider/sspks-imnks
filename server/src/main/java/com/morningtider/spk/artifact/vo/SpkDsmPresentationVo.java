package com.morningtider.spk.artifact.vo;

import com.morningtider.spk.artifact.dto.SpkDsmPresentationDto;

/**
 * 安装包版本详情可查看的 DSM 套件声明。
 */
public record SpkDsmPresentationVo(String chineseDescription,
    String description,
    String maintainer,
    String maintainerUrl,
    String distributor,
    String distributorUrl,
    String dependencies,
    String pkgDeps,
    String adminProtocol,
    String adminPort,
    String adminUrl,
    String dsmAppName,
    boolean containerRuntimeDeclared) {
    /**
     * 将产物声明转换为管理端视图。
     *
     * @param declaration 当前产物声明
     * @return 用于展示的字段
     */
    public static SpkDsmPresentationVo from(SpkDsmPresentationDto declaration) {
        return new SpkDsmPresentationVo(declaration.chineseDescription(),
            declaration.description(),
            declaration.maintainer(),
            declaration.maintainerUrl(),
            declaration.distributor(),
            declaration.distributorUrl(),
            declaration.dependencies(),
            declaration.pkgDeps(),
            declaration.adminProtocol(),
            declaration.adminPort(),
            declaration.adminUrl(),
            declaration.dsmAppName(),
            declaration.containerRuntimeDeclared());
    }
}
