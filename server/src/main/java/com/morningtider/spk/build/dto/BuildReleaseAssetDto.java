package com.morningtider.spk.build.dto;

import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import java.util.Comparator;
import java.util.List;

/** 只允许向应用构建公开固定发行版的文件名、字节数和 SHA-256。 */
public record BuildReleaseAssetDto(String name, long size, String digest) {
    /** 丢弃不属于当前仓库和标签的链接，禁止把认证信息或下载参数写入构建。 */
    public static List<BuildReleaseAssetDto> snapshot(UpstreamCheckDto check) {
        String repository = check.repository();
        if (check.credentialId() != null ||
            !repository.matches("https://github[.]com/[a-zA-Z0-9-]+/[a-zA-Z0-9_.-]+/?") ||
            !List.of("RELEASE", "TAG", "LATEST_TAG").contains(check.candidate().source())) return List.of();
        String prefix =
            repository.replaceFirst("/$", "").replaceFirst("[.]git$", "") +
            "/releases/download/" +
            check.candidate().ref() +
            "/";
        return check
            .candidate()
            .assets()
            .stream()
            .filter(asset ->
                    asset.name().matches("[a-zA-Z0-9][a-zA-Z0-9._+-]{0,254}") &&
                    asset.size() > 0 &&
                    asset.digest() != null &&
                    asset.digest().matches("sha256:[a-f0-9]{64}") &&
                    (prefix + asset.name()).equals(asset.downloadUrl()))
            .sorted(Comparator.comparing(UpstreamAssetDto::name))
            .map(asset ->
                new BuildReleaseAssetDto(asset.name(),
                    asset.size(),
                    asset.digest()))
            .toList();
    }
}
