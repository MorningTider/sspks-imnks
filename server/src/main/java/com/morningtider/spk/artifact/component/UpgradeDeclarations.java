package com.morningtider.spk.artifact.component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.artifact.component.SpkUpgradeRelease.Contract;
import com.morningtider.spk.artifact.dto.TrustedBindingDto;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import jakarta.annotation.PostConstruct;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.system.ApplicationHome;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * 只合并安装时迁移的受信基线和运维目录提供的声明。按完整条目追加，不能通过覆盖子字段放宽已发布的验收要求。
 */
@Component
public class UpgradeDeclarations {

    private static final String CONTRACTS = "upgrade-contracts.json";
    private static final String EXTENSIONS = "acceptance-extensions.json";
    private static final String PACKAGE_ID = "[A-Za-z0-9_.-]{1,128}";
    private static final String VERIFIER = "[a-z0-9_-]{1,80}";
    private static final int MAX_BYTES = 4 << 20;

    @Value("${SPK_ACCEPTANCE_CONFIG:}")
    private String configDirectory;

    @Value("${SPK_ACCEPTANCE_BASELINE:}")
    private String baselineDirectory;

    private Loaded loaded;

    /**
     * 启动时读取受信声明。文件丢失或格式错误时不能退回无门禁状态。
     */
    @PostConstruct
    public void load() {
        File source = new ApplicationHome(SpkUpgradeRelease.class).getSource();
        Path baseline = null;
        if (source != null && source.isFile()) {
            Path directory = source.toPath().toAbsolutePath().getParent();
            // 单机发行包的 JAR 和 Worker 必须读取同一份安装基线。独立容器使用持久卷。
            if (Files.exists(directory.resolve("sspks"),
                    LinkOption.NOFOLLOW_LINKS)) {
                baseline = directory.resolve("sspks/config");
            } else if ("platform.jar".equals(source.getName()) &&
                (baselineDirectory == null || baselineDirectory.isBlank())) {
                throw new ArtifactException(ArtifactErrorCode.SPK_UPGRADE_CONTRACT_INVALID);
            }
        }
        if (baseline == null &&
            baselineDirectory != null &&
            !baselineDirectory.isBlank()) baseline = Path.of(baselineDirectory);
        loaded = UpgradeDeclarations.load(baseline, configDirectory);
    }

    /**
     * @return 启动时核验的绑定清单
     */
    public List<TrustedBindingDto> bindings() {
        return loaded.bindings();
    }

    /**
     * 比对执行端基线，旧执行端不能领取带受信参数的任务。
     *
     * @param fingerprint 执行端按顺序上报的两份文件摘要
     * @return 是否可向该执行端下发参数
     */
    public boolean compatible(String fingerprint) {
        return ((fingerprint == null && loaded.templates().isEmpty()) ||
            (extensionsSha256() + " " + contractsSha256()).equals(fingerprint));
    }

    /**
     * @return 业务协议文件摘要
     */
    public String extensionsSha256() {
        return loaded.extensionsSha256();
    }

    /**
     * @return 迁移契约文件摘要
     */
    public String contractsSha256() {
        return loaded.contractsSha256();
    }

    /**
     * 获取一份独立的受信定义，禁止通过共享协议修改其他套件。
     *
     * @param id 已由安装流程迁入的套件
     * @return 部署基线的深复制，仅限进程内部使用
     */
    public ObjectNode template(String id) {
        ObjectNode profile = loaded.templates().get(id);
        if (profile == null) throw new ArtifactException(ArtifactErrorCode.BINDING_MISSING);
        return profile.deepCopy();
    }

    /**
     * 参数替换后再次走与安装相同的声明校验。
     *
     * @param definition 完整绑定
     */
    public void validate(ObjectNode definition) {
        if (definition.has("contract")) migration(definition);
        else verifyExercise(object(definition.get("profile")));
    }

    boolean hasContract(String id) {
        return loaded.contracts().containsKey(id);
    }

    Contract contract(String id, ObjectNode changes) {
        if (changes == null || changes.isEmpty()) return loaded
            .contracts()
            .get(id);
        ObjectNode original = template(id);
        ObjectNode values = BindingParameters.values(original);
        values.setAll(changes);
        return migration(BindingParameters.apply(original, values));
    }

    private static Contract migration(ObjectNode definition) {
        ObjectNode contract = object(definition.get("contract"));
        ObjectNode profile = object(definition.get("profile"));
        verifyMigration(profile);
        ObjectNode selected = UpgradeArchive.JSON.createObjectNode();
        selected.set(text(contract.get("verifier")), profile);
        try {
            return resolve(contract, selected);
        } catch (IOException e) {
            throw new ArtifactException(ArtifactErrorCode.SPK_UPGRADE_CONTRACT_INVALID,
                e);
        }
    }

    record Loaded(Map<String, Contract> contracts,
        List<TrustedBindingDto> bindings,
        Map<String, ObjectNode> templates,
        String extensionsSha256,
        String contractsSha256) {}

    /**
     * 启动时一次性关联套件与验证器，失败时阻止服务带着不完整的审批条件启动。
     *
     * @param baseline 安装目录的基线，开发环境使用空白基线
     * @param configured 可选的受信增量目录
     * @return 生效的契约及只读摘要
     */
    static Loaded load(Path baseline, String configured) {
        try {
            if (baseline != null) require(baseline.isAbsolute() && baseline.toRealPath().equals(baseline));
            ObjectNode manifest = read(baseline, "baseline.json", null);
            require(manifest.size() == 2);
            ObjectNode contracts = read(baseline,
                CONTRACTS,
                text(manifest.path(CONTRACTS)));
            ObjectNode extensions = read(baseline,
                EXTENSIONS,
                text(manifest.path(EXTENSIONS)));
            verifyExtensions(extensions, contracts);
            Set<String> installed = new HashSet<>(contracts.properties().stream().map(Map.Entry::getKey).toList());
            extensions
                .path("bindings")
                .fieldNames()
                .forEachRemaining(installed::add);
            Map<String, ObjectNode> templates = new HashMap<>();
            for (String id : installed) {
                ObjectNode definition = UpgradeArchive.JSON.createObjectNode();
                if (contracts.has(id)) {
                    JsonNode contract = contracts.get(id);
                    definition.set("contract", contract);
                    definition.set("profile",
                        extensions
                            .path("migrations")
                            .get(text(contract.get("verifier"))));
                } else {
                    definition.set("profile",
                        extensions
                            .path("profiles")
                            .get(text(extensions.path("bindings").get(id))));
                }
                templates.put(id, definition);
            }
            if (configured != null && !configured.isEmpty()) {
                Path directory = Path.of(configured);
                require(directory.isAbsolute() &&
                        Files.isDirectory(directory,
                            LinkOption.NOFOLLOW_LINKS) &&
                        directory.toRealPath().equals(directory));
                append(contracts, read(directory, CONTRACTS, null));
                for (Map.Entry<String, JsonNode> group : read(directory,
                    EXTENSIONS,
                    null).properties()) {
                    append(object(extensions.path(group.getKey())),
                        object(group.getValue()));
                }
            }
            verifyExtensions(extensions, contracts);
            Map<String, Contract> rules = new HashMap<>();
            for (Map.Entry<String, JsonNode> entry : contracts.properties()) {
                require(entry.getKey().matches(PACKAGE_ID));
                rules.put(entry.getKey(),
                    resolve(object(entry.getValue()),
                        extensions.path("migrations")));
            }
            List<TrustedBindingDto> summaries = new ArrayList<>();
            for (Map.Entry<String, JsonNode> binding : extensions
                .path("bindings")
                .properties()) {
                String key = binding.getKey();
                String name = text(binding.getValue());
                JsonNode profile = extensions.path("profiles").path(name);
                summaries.add(new TrustedBindingDto(key,
                        name,
                        text(profile.path("phase")),
                        profile.path("platform").asText("linux/amd64"),
                        installed.contains(key) ? "BASELINE" : "OPERATOR",
                        profile.has("postgres") ? "POSTGRES" : "HTTP",
                        null,
                        null));
            }
            rules.forEach((key, rule) ->
                summaries.add(new TrustedBindingDto(key,
                        rule.verifier(),
                        "upgrade",
                        rule.platform(),
                        installed.contains(key) ? "BASELINE" : "OPERATOR",
                        "MIGRATION",
                        null,
                        null)));
            summaries.sort(Comparator.comparing(TrustedBindingDto::packageId));
            return new Loaded(Map.copyOf(rules),
                List.copyOf(summaries),
                Map.copyOf(templates),
                text(manifest.get(EXTENSIONS)),
                text(manifest.get(CONTRACTS)));
        } catch (IOException | IllegalArgumentException invalid) {
            throw new ArtifactException(ArtifactErrorCode.SPK_UPGRADE_CONTRACT_INVALID,
                invalid);
        }
    }

    private static ObjectNode read(Path directory,
        String file,
        String expected) throws IOException {
        Path path = directory == null ? null : directory.resolve(file);
        if (path != null) require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS));
        try (InputStream input = path == null
                ? new ClassPathResource(file).getInputStream()
                : Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] content = input.readNBytes(MAX_BYTES + 1);
            require(content.length <= MAX_BYTES &&
                    (expected == null ||
                        expected.equals(DigestUtils.sha256Hex(content))));
            return object(UpgradeArchive.JSON.readTree(content));
        }
    }

    private static void append(ObjectNode target, ObjectNode extra) {
        for (Map.Entry<String, JsonNode> entry : extra.properties()) {
            String key = entry.getKey();
            if (target.has(key)) require(target.get(key).equals(entry.getValue()));
            else target.set(key, entry.getValue());
        }
    }

    private static void verifyExtensions(ObjectNode extensions,
        ObjectNode contracts) {
        require(extensions.size() == 3);
        ObjectNode profiles = object(extensions.path("profiles"));
        for (Map.Entry<String, JsonNode> entry : profiles.properties()) {
            require(!entry.getKey().isBlank() && !object(entry.getValue()).isEmpty());
        }
        for (Map.Entry<String, JsonNode> binding : object(extensions.path("bindings")).properties()) {
            String packageId = binding.getKey();
            // 验收器按包名选择一种执行方式，重叠绑定会使另一组要求意外失效。
            require(packageId.matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}") &&
                    !contracts.has(packageId));
            verifyExercise(object(profiles.path(text(binding.getValue()))));
        }
        for (Map.Entry<String, JsonNode> entry : object(extensions.path("migrations")).properties()) {
            require(entry.getKey().matches(VERIFIER));
            verifyMigration(object(entry.getValue()));
        }
    }

    private static void verifyExercise(ObjectNode profile) {
        if (profile.has("platform")) verifyPlatform(profile.get("platform"));
        require(!profile.has("module") &&
                Set.of("build", "verify").contains(text(profile.path("phase"))));
        String runtime = text(profile.path("runtime"));
        require("standard".equals(runtime) || "unix-user".equals(runtime));
        for (String image : List.of("runnerImage", "nodeImage")) {
            if (profile.has(image)) require(text(profile.get(image)).matches("sha256:[a-f0-9]{64}"));
        }
        boolean node = false;
        if (profile.has("aliases")) {
            for (JsonNode alias : object(profile.get("aliases"))) {
                if ("node".equals(alias.textValue())) node = true;
            }
        }
        require(node == profile.has("nodeImage"));
        if (profile.has("postgres")) {
            require("unix-user".equals(runtime) &&
                    profile.path("postgres").path("major").isIntegralNumber());
        } else {
            ObjectNode groups = object(profile.path("http").path("groups"));
            for (String name : List.of("seed",
                "verify",
                "restart",
                "restore")) {
                require(groups.path(name).isArray() && !groups.path(name).isEmpty());
            }
            require(!object(profile.path("backup")).isEmpty());
        }
    }

    private static void verifyPlatform(JsonNode value) {
        String platform = text(value);
        require("linux/amd64".equals(platform) || "linux/arm64".equals(platform));
    }

    private static void verifyMigration(ObjectNode profile) {
        JsonNode major = profile.path("postgresMajor");
        require(major.isIntegralNumber() &&
                major.canConvertToInt() &&
                major.intValue() > 0);
        verifyPlatform(profile.path("sourceChecks").path("platform"));
        for (String field : List.of("sourceArchive",
            "sourceRecord",
            "sourceTools",
            "sourceHooks",
            "sourceMigrations",
            "program",
            "controller",
            "storage",
            "workingDirectory",
            "migration",
            "launch")) {
            if (profile.has(field)) relative(profile.path(field));
        }
        for (String group : List.of("tools", "requiredFiles")) {
            if (profile.has(group)) {
                require(profile.path(group).isArray());
                for (JsonNode file : profile.path(group)) relative(file);
            }
        }
        JsonNode journal = object(profile.path("journal"));
        require(journal.size() == 6);
        String suffix = text(journal.path("suffix"));
        require(suffix.matches("\\.[A-Za-z0-9]+") &&
                !relative(journal.path("path")).endsWith(suffix));
        Set<String> columns = new HashSet<>();
        for (String field : List.of("entries", "name", "time", "index")) {
            String name = text(journal.path(field));
            require(name.matches("[A-Za-z_][A-Za-z0-9_]*") &&
                    ("entries".equals(field) || columns.add(name)));
        }
    }

    private static Contract resolve(ObjectNode declaration,
        JsonNode migrations) throws IOException {
        ObjectNode profile = object(migrations.path(text(declaration.path("verifier"))));
        ObjectNode requirements = object(declaration.path("requirements"));
        require(requirements.has("postgresMajor"));
        Set<String> evidence = Set.of("postgresMajor",
            "databaseImage",
            "runnerImage",
            "sourceChecks");
        for (Map.Entry<String, JsonNode> entry : requirements.properties()) {
            require(evidence.contains(entry.getKey()) &&
                    !entry.getValue().isNull() &&
                    entry.getValue().equals(profile.path(entry.getKey())));
        }
        Set<String> files = new HashSet<>();
        for (String field : List.of("migrations",
            "metadata",
            "policy",
            "receipt",
            "inventory")) {
            String file = relative(declaration.path(field));
            for (String other : files) {
                require(!file.startsWith(other + "/") &&
                        !other.startsWith(file + "/"));
            }
            require(files.add(file));
        }
        text(declaration.path("kind"));
        text(declaration.path("dependency"));
        JsonNode checks = declaration.path("checks");
        require(checks.isArray() && !checks.isEmpty());
        Set<String> unique = new HashSet<>();
        Set<String> supported = Set.of("appendOnlySql",
            "previousSchemaReviewed",
            "isolatedPg" +
                profile.path("postgresMajor").intValue() +
                "Migration",
            "isolatedHttpImports",
            "interruptedRetry",
            "healthCheck");
        for (JsonNode check : checks)
            require(supported.contains(text(check)) && unique.add(text(check)));
        require(!declaration.has("journal") && !declaration.has("platform"));
        ObjectNode resolved = declaration.deepCopy();
        resolved.set("journal", profile.path("journal"));
        resolved.set("platform", profile.path("sourceChecks").path("platform"));
        return UpgradeArchive.JSON.treeToValue(resolved, Contract.class);
    }

    private static String relative(JsonNode value) {
        String path = text(value);
        require(path.matches("[A-Za-z0-9_-][A-Za-z0-9_./-]*") &&
                path.equals(Path.of(path).normalize().toString()));
        return path;
    }

    private static String text(JsonNode value) {
        require(value.isTextual() && !value.textValue().isBlank());
        return value.textValue();
    }

    private static ObjectNode object(JsonNode value) {
        require(value != null && value.isObject());
        return (ObjectNode) value;
    }

    private static void require(boolean condition) {
        if (!condition) throw new ArtifactException(ArtifactErrorCode.SPK_UPGRADE_CONTRACT_INVALID);
    }
}
