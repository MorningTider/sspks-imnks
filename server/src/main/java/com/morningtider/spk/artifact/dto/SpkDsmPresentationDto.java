package com.morningtider.spk.artifact.dto;

import java.util.Map;

/**
 * 已入库 SPK 向 DSM 提供的展示、运行入口和依赖声明。
 */
public record SpkDsmPresentationDto(String chineseDescription,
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
     * 从安装包的 INFO 字段和运行依赖检测结果构造声明。
     *
     * @param info 已解析的 INFO 字段
     * @param pkgDeps 独立的 PKG_DEPS 文件内容，缺失时为空引用
     * @param containerRuntimeDeclared 是否声明容器运行时或 DSM Docker 项目
     * @return 当前产物声明
     */
    public static SpkDsmPresentationDto from(Map<String, String> info,
        String pkgDeps,
        boolean containerRuntimeDeclared) {
        return new SpkDsmPresentationDto(info.get("description_chs"),
            info.get("description"),
            info.get("maintainer"),
            info.get("maintainer_url"),
            info.get("distributor"),
            info.get("distributor_url"),
            info.get("install_dep_packages"),
            pkgDeps,
            info.get("adminprotocol"),
            info.get("adminport"),
            info.get("adminurl"),
            info.get("dsmappname"),
            containerRuntimeDeclared);
    }
}
