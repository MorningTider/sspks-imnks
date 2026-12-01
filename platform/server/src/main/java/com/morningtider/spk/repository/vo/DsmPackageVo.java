package com.morningtider.spk.repository.vo;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * DSM 套件中心使用的套件条目。
 */
public record DsmPackageVo(
    String version,
    String dname,
    String desc,
    String link,
    long size,
    String md5,
    String deppkgs,
    String depsers,
    String conflictpkgs,
    List<String> thumbnail,
    boolean thirdparty,
    @JsonProperty("package") String packageId
) {}
