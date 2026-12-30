package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.artifact.support.SpkVersion;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 各 Git 来源共用的稳定标签、发行版本和回退判定，按套件版本的数字段排序。 */
final class GitVersions {

    private GitVersions() {}

    private static final String VERSION_CORE =
        "v?([0-9]+)[.]([0-9]+)(?:[.]([0-9]+)(?:[.]([0-9]+))?)?";
    private static final String BUILD_METADATA =
        "[+][A-Za-z0-9-]+(?:[.][A-Za-z0-9-]+)*";
    private static final Pattern METADATA_SUFFIX = Pattern.compile(BUILD_METADATA + "$");
    private static final Pattern STABLE_VERSION = Pattern.compile(VERSION_CORE + "(?:-r?([0-9]+))?(?:" + BUILD_METADATA + ")?");
    private static final Pattern RELEASE_VERSION = Pattern.compile(VERSION_CORE +
            "(?:-r?([0-9]+)|-([A-Za-z0-9-]+(?:[.][A-Za-z0-9-]+)*))?" +
            "(?:" +
            BUILD_METADATA +
            ")?");

    // 版本比较与附件名展开忽略构建元数据。Git 定位和审计保留完整标签。
    static String withoutMetadata(String tag) {
        return METADATA_SUFFIX.matcher(tag).replaceFirst("");
    }

    static VersionTag versionTag(String name, String prefix) {
        if (name.length() > 255 || !name.startsWith(prefix)) {
            return null;
        }
        Matcher matcher = STABLE_VERSION.matcher(name.substring(prefix.length()));
        if (!matcher.matches()) {
            return null;
        }
        return new VersionTag(name, versionNumbers(matcher));
    }

    // 按生成的 SPK 版本保留数字段顺序。三段标签的 -r 修订号紧跟第三段。
    private static List<BigInteger> versionNumbers(Matcher match) {
        List<BigInteger> numbers = new ArrayList<>(5);
        for (int index = 1; index <= 5; index++) {
            String part = match.group(index);
            if (part != null) numbers.add(new BigInteger(part));
        }
        return numbers;
    }

    record VersionTag(String name,
        List<BigInteger> version) implements Comparable<VersionTag> {
        @Override
        public int compareTo(VersionTag other) {
            int order = compareNumbers(other);
            return order == 0 ? name.compareTo(other.name) : order;
        }

        private int compareNumbers(VersionTag other) {
            return SpkVersion.compareParts(version, other.version);
        }
    }

    static ReleaseVersion releaseVersion(String tag, boolean prerelease) {
        if (tag.length() > 255) {
            return null;
        }
        Matcher match = RELEASE_VERSION.matcher(tag);
        if (!match.matches()) {
            return null;
        }
        String suffix = match.group(6);
        return new ReleaseVersion(versionNumbers(match),
            suffix == null ? List.of() : List.of(suffix.split("[.]")),
            prerelease);
    }

    static boolean isVersionDecrease(String source,
        String prefix,
        String previous,
        String next) {
        if ("RELEASE".equals(source)) {
            if (!previous.startsWith(prefix) || !next.startsWith(prefix)) {
                return false;
            }
            ReleaseVersion before = releaseVersion(previous.substring(prefix.length()),
                false);
            ReleaseVersion after = releaseVersion(next.substring(prefix.length()),
                false);
            return (before != null && after != null && after.compareTo(before) < 0);
        }
        if ("TAG".equals(source)) {
            VersionTag before = versionTag(previous, prefix);
            VersionTag after = versionTag(next, prefix);
            return (before != null &&
                after != null &&
                after.compareNumbers(before) < 0);
        }
        return false;
    }

    record ReleaseVersion(List<BigInteger> numbers,
        List<String> suffix,
        boolean prerelease) implements Comparable<ReleaseVersion> {
        @Override
        public int compareTo(ReleaseVersion other) {
            int order = SpkVersion.compareParts(numbers, other.numbers);
            if (order != 0) return order;
            boolean stable = suffix.isEmpty() && !prerelease;
            boolean otherStable = other.suffix.isEmpty() && !other.prerelease;
            if (stable != otherStable) return Boolean.compare(stable,
                otherStable);
            for (int index = 0;
                index < Math.min(suffix.size(), other.suffix.size());
                index++) {
                String left = suffix.get(index);
                String right = other.suffix.get(index);
                boolean leftNumeric = left.matches("[0-9]+");
                boolean rightNumeric = right.matches("[0-9]+");
                int result =
                    leftNumeric && rightNumeric
                        ? new BigInteger(left).compareTo(new BigInteger(right))
                        : leftNumeric != rightNumeric
                          ? Boolean.compare(rightNumeric, leftNumeric)
                          : left.compareTo(right);
                if (result != 0) return result;
            }
            return Integer.compare(suffix.size(), other.suffix.size());
        }
    }
}
