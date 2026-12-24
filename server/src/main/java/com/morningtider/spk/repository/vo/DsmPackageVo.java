package com.morningtider.spk.repository.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * DSM 套件中心使用的套件条目。
 */
public record DsmPackageVo(String version,
    String dname,
    String desc,
    String link,
    long size,
    String md5,
    String deppkgs,
    String depsers,
    String conflictpkgs,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> category,
    List<String> thumbnail,
    boolean thirdparty,
    String maintainer,
    @JsonProperty("maintainer_url") String maintainerUrl,
    String distributor,
    @JsonProperty("distributor_url") String distributorUrl,
    String changelog,
    boolean qinst,
    boolean qstart,
    boolean qupgrade,
    boolean start,
    @JsonProperty("silent_install") boolean silentInstall,
    @JsonProperty("silent_uninstall") boolean silentUninstall,
    @JsonProperty("silent_upgrade") boolean silentUpgrade,
    @JsonProperty("auto_upgrade_from") String autoUpgradeFrom,
    @JsonProperty("package") String packageId) implements DsmRepositoryVo.Entry {}
