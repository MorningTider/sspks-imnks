package com.morningtider.spk.platform.component;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 使用小型固定版本检查协议。二进制文件核对完整摘要，可变索引核对其中已发布版本的固定记录。
 */
record DependencySamples(String path, String expected) {
    private static final String WHEEL =
        "4721f391ed90541fddacab5acf947aa0d3dc7d27b2e1e8eda2be8970586c3274";
    private static final String PHAR =
        "8e8829ec2b97fcb05158236984bc252bef902e7b8ff65555a1eeda4ec13fb82b";
    private static final String COMMIT =
        "7fd1a60b01f91b314f59955a4e4d4e80d8edf11d";
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final String NUGET_OFFICIAL = "https://api.nuget.org";
    private static final String NUGET_FILE =
        "/v3-flatcontainer/newtonsoft.json/13.0.3/newtonsoft.json.13.0.3.nupkg";
    private static final String NUGET_CATALOG =
        "/v3/catalog0/data/2023.03.08.07.46.17/newtonsoft.json.13.0.3.json";

    // 仅比较已知路径，绝不将注册记录中的任意 URL 传给 HTTP 客户端。
    static String nugetEntry(byte[] bytes, String base) {
        try {
            JsonNode entry = JSON.readTree(bytes);
            String catalog = entry.path("catalogEntry").asText();
            String file = entry.path("packageContent").asText();
            if ((catalog.equals(NUGET_OFFICIAL + NUGET_CATALOG) ||
                    catalog.equals(base + NUGET_CATALOG)) &&
                (file.equals(NUGET_OFFICIAL + NUGET_FILE) ||
                    file.equals(base + NUGET_FILE))) return catalog;
        } catch (IOException invalid) {
            return null;
        }
        return null;
    }

    static DependencySamples nugetRegistration() {
        return new DependencySamples("/v3/registration5-gz-semver2/newtonsoft.json/13.0.3.json",
            null);
    }

    static DependencySamples select(String ecosystem) {
        return switch (ecosystem) {
            case "npm" -> new DependencySamples("/is-number/-/is-number-7.0.0.tgz",
                "7b75c1057198cf97696909a9bee176c9c5e9bcb5b03bf3ecef2f484defadd51e");
            case "python" -> new DependencySamples("/packages/b7/ce/149a00dd41f10bc29e5921b496af8b574d8413afcd5e30dfa0ed46c2cc5e/six-1.17.0-py2.py3-none-any.whl",
                WHEEL);
            case "pypi" -> new DependencySamples("/pypi/six/1.17.0/json", null);
            case "maven", "maven-check" -> new DependencySamples("/junit/junit/4.13.2/junit-4.13.2.jar",
                "8e495b634469d64fb8acfa3495a065cbacc8a0fff55ce1e31007be4c16dc57d3");
            case "go" -> new DependencySamples("/rsc.io/quote/@v/v1.5.2.zip",
                "643fcf8ef4e4cbb8f910622c42df3f9a81f3efe8b158a05825a81622c121ca0a");
            case "cargo" -> new DependencySamples("/crates/itoa/itoa-1.0.11.crate",
                "49f1f14873335454500d59611f1cf4a4b0f786f9ac11f4312a78e4cf2566695b");
            case "nuget-files" -> new DependencySamples("/newtonsoft.json/13.0.3/newtonsoft.json.13.0.3.nupkg",
                "872fc189e638ab1056555b03aaa38f68bcb54286e221aa646eb1129babf63c77");
            case "nuget" -> new DependencySamples(NUGET_CATALOG, null);
            case "composer" -> new DependencySamples("/download/2.8.9/composer.phar",
                PHAR);
            case "github-tree" -> new DependencySamples("/repos/octocat/Hello-World/git/trees/" +
                    COMMIT +
                    "?recursive=1",
                null);
            case "github-zip" -> new DependencySamples("/octocat/Hello-World/zip/" + COMMIT,
                "586399d9b308be2f280c41fb0d45b9d7c0d53878ae4f99961b7dd0086a679522");
            case "tool-npm" -> new DependencySamples("/yarn", null);
            case "tool-pypi" -> new DependencySamples("/pypi/cmake/json", null);
            case "packagist", "tool-packagist" -> new DependencySamples("/p2/composer/composer.json",
                null);
            case "tool-composer" -> new DependencySamples("/download/2.8.9/composer.phar.sha256sum",
                null);
            default -> throw new IllegalArgumentException();
        };
    }

    boolean matches(String ecosystem,
        byte[] bytes,
        String digest,
        String nugetEntry) {
        if (expected != null) return expected.equals(digest);
        if ("tool-composer".equals(ecosystem)) return new String(bytes,
            StandardCharsets.US_ASCII)
            .strip()
            .matches(PHAR + " +composer[.]phar");
        try {
            JsonNode data = JSON.readTree(bytes);
            return switch (ecosystem) {
                case "pypi" -> hasFile(data.path("urls"), WHEEL);
                case "tool-pypi" -> hasFile(data.at("/releases/3.31.6"),
                    "2297e9591307d9c61e557efe737bcf4d7c13a30f1f860732f684a204fee24dca");
                case "tool-npm" -> "sha512-prL3kGtyG7o9Z9Sv8IPfBNrWTDmXB4Qbes8A9rEzt6wkJV8mUvoirjU0Mp3GGAU06Y0XQyA3/2/RQFVuK7MTfg==".equals(data.at("/versions/1.22.22/dist/integrity").asText());
                case "packagist", "tool-packagist" -> hasComposer(data.at("/packages/composer~1composer"));
                case "nuget" -> nugetEntry != null &&
                    nugetEntry.equals(data.path("@id").asText()) &&
                    data.path("packageSize").isIntegralNumber() &&
                    "2441966".equals(data.path("packageSize").asText()) &&
                    "Newtonsoft.Json".equalsIgnoreCase(data.path("id").asText()) &&
                    "13.0.3".equals(data.path("version").asText()) &&
                    "SHA512".equalsIgnoreCase(data.path("packageHashAlgorithm").asText()) &&
                    "mbJSvHfRxfX3tR/U6n1WU+mWHXswYc+SB/hkOpx8yZZe68hNZGfymJu0cjsaJEkVzCMqePiU6LdIyogqfIn7kg==".equals(data.path("packageHash").asText());
                case "github-tree" -> COMMIT.equals(data.path("sha").asText()) &&
                    "980a0d5f19a64b4b30a87d4206aade58726b60e3".equals(data.at("/tree/0/sha").asText());
                default -> false;
            };
        } catch (IOException malformed) {
            return false;
        }
    }

    private static boolean hasComposer(JsonNode packages) {
        for (JsonNode pkg : packages) {
            if ("2.8.9".equals(pkg.path("version").asText()) &&
                "b4e6bff2db7ce756ddb77ecee958a0f41f42bd9d".equals(pkg.at("/source/reference").asText())) return true;
        }
        return false;
    }

    private static boolean hasFile(JsonNode files, String digest) {
        for (JsonNode file : files)
            if (digest.equals(file.at("/digests/sha256").asText())) return true;
        return false;
    }
}
