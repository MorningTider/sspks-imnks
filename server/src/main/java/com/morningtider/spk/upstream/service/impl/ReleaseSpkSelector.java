package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 统一处理项目预览、定时检查和实际取件。带版本变量的规则必须匹配完整文件名。
 */
final class ReleaseSpkSelector {

    private static final String VARIABLE = "{version}";
    private static final Pattern VERSION = Pattern.compile("([0-9]+(?:[.][0-9]+)+(?:-r?[0-9]+)?)$");
    private static final Pattern NAME = Pattern.compile("[a-z0-9._-]*(?:[{]version[}][a-z0-9._-]*)?[.]spk");

    private ReleaseSpkSelector() {}

    static boolean valid(String rule) {
        return rule.length() <= 128 && NAME.matcher(rule).matches();
    }

    static UpstreamAssetDto select(UpstreamCandidateDto release, String rule) {
        return requireUnique(filter(release, rule));
    }

    private static UpstreamAssetDto requireUnique(List<UpstreamAssetDto> selected) {
        if (selected.size() != 1 ||
            selected.getFirst().digest() == null ||
            !selected.getFirst().digest().matches("sha256:[A-Fa-f0-9]{64}")) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_ASSET_AMBIGUOUS);
        }
        return selected.getFirst();
    }

    static List<UpstreamAssetDto> filter(UpstreamCandidateDto release,
        String rule) {
        String normalized = rule.toLowerCase(Locale.ROOT);
        if (!normalized.contains(VARIABLE)) {
            return release
                .assets()
                .stream()
                .filter(asset -> {
                    String name = asset.name().toLowerCase(Locale.ROOT);
                    return name.endsWith(".spk") && name.endsWith(normalized);
                })
                .toList();
        }
        if (release.ref() == null) return List.of();
        Matcher version = VERSION.matcher(GitVersions.withoutMetadata(release.ref()));
        if (!valid(normalized) || !version.find()) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_TAG_VERSION);
        }
        String expected = normalized.replace(VARIABLE, version.group(1));
        // 上游标签可能为 -rN，附件使用 DSM 的 -N。两种写法同时出现时拒绝歧义。
        String dsm = normalized.replace(VARIABLE,
            version.group(1).replace("-r", "-"));
        List<UpstreamAssetDto> selected = release
            .assets()
            .stream()
            .filter(asset ->
                    expected.equalsIgnoreCase(asset.name()) ||
                    dsm.equalsIgnoreCase(asset.name()))
            .toList();
        // 上游可能先发布标签，稍后才上传附件。缺包或有歧义时不推进检测基线。
        requireUnique(selected);
        return selected;
    }
}
