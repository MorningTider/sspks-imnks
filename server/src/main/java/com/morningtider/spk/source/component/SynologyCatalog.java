package com.morningtider.spk.source.component;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.artifact.support.DsmCompatibility;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.SpkArchitecture;
import com.morningtider.spk.artifact.support.SpkVersion;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 仅解析公开机型的 DSM 稳定版目录，下载项必须与机型、系统构建、芯片和套件同时匹配。 */
final class SynologyCatalog {

    private static final Pattern MODEL = Pattern.compile("([a-z]{0,4})([0-9]{2,6}[a-z0-9+.-]{0,12})");
    private static final String DOWNLOAD =
        "https://global.synologydownload.com/download/Package/spk/";

    record Profile(String product,
        String arch,
        String major,
        String minor,
        String version,
        String build) {
        static Profile from(DsmTarget target, String firmware) {
            if (target == null ||
                DsmTarget.device(target.unique(), target.arch()) == null ||
                !DsmCompatibility.supportedMinimum(firmware)) return null;
            String model = target
                .unique()
                .substring(("synology_" + target.arch() + "_").length());
            Matcher parts = MODEL.matcher(model);
            if (!parts.matches()) return null;
            String prefix = parts.group(1).isEmpty()
                ? "DS"
                : parts.group(1).toUpperCase(Locale.ROOT);
            String[] os = firmware.split("-");
            String[] series = os[0].split("[.]");
            return new Profile(prefix + parts.group(2),
                target.arch(),
                series[0],
                series[1],
                os[0],
                os[1]);
        }

        private boolean matches(JsonNode os) {
            String series = major + "." + minor;
            String full = os.path("build_ver").asText();
            return ("DSM".equals(os.path("type").asText()) &&
                os.path("rc").isBoolean() &&
                !os.path("rc").asBoolean() &&
                !os.path("cannot_download").asBoolean(true) &&
                build.equals(os.path("build_num").asText()) &&
                (version.equals(full) ||
                    (version.equals(series) &&
                        full.matches(major + "[.]" + minor + "[.][0-9]+"))));
        }
    }

    record File(String version, URI url) {}

    private SynologyCatalog() {}

    static Map<String, File> parse(Profile profile, JsonNode result) {
        JsonNode info = result.path("info");
        JsonNode os = info
            .path("system")
            .path("detail")
            .path(0)
            .path("items")
            .path(0);
        JsonNode groups = info.path("packages").path("detail");
        if (!result.path("success").isBoolean() ||
            !result.path("success").asBoolean() ||
            !(profile.major + "." + profile.minor).equals(info.path("productVer").asText()) ||
            !profile.matches(os) ||
            !groups.isArray()) throw new IllegalArgumentException();
        String suffix =
            "\\?model=" +
            Pattern.quote(URLEncoder.encode(profile.product, StandardCharsets.UTF_8)) +
            "&bays=[0-9]+&dsm_version=" +
            Pattern.quote(os.path("build_ver").asText()) +
            "&build_number=" +
            profile.build;
        Map<String, File> files = new HashMap<>();
        Set<String> seen = new HashSet<>();
        for (JsonNode group : groups) {
            JsonNode packages = group.path("items");
            if (!packages.isArray()) throw new IllegalArgumentException();
            for (JsonNode item : packages) {
                if (seen.size() >= 1024) throw new IllegalArgumentException();
                String id = item.path("package").asText();
                String version = item.path("version").asText();
                if (!id.matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}") ||
                    !item.path("beta").isBoolean() ||
                    item.path("beta").asBoolean() ||
                    !item.path("tag").asText().isEmpty() ||
                    version.length() > 96 ||
                    !SpkVersion.isNumeric(version)) continue;
                if (!seen.add(id)) {
                    files.remove(id);
                    continue;
                }
                Pattern link = Pattern.compile(Pattern.quote(DOWNLOAD + id + "/" + version + "/" + id + "-") +
                        "([a-zA-Z0-9_]{1,40})" +
                        Pattern.quote("-" + version + ".spk") +
                        suffix);
                for (JsonNode file : item.path("files")) {
                    String address = file.path("url").asText();
                    Matcher match = link.matcher(address);
                    if (match.matches() &&
                        SpkArchitecture.accepts(match.group(1), profile.arch)) {
                        files.put(id, new File(version, URI.create(address)));
                        break;
                    }
                }
            }
        }
        return Map.copyOf(files);
    }
}
