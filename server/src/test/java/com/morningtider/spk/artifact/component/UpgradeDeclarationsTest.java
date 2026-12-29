package com.morningtider.spk.artifact.component;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.artifact.component.SpkUpgradeRelease.Contract;
import com.morningtider.spk.artifact.component.SpkUpgradeRelease.Evidence;
import com.morningtider.spk.artifact.component.SpkUpgradeRelease.Identity;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * 验证新增套件可仅靠受信声明切换日志格式、脚本目录和目标架构，同时保留内置门禁。
 */
class UpgradeDeclarationsTest {

    private static final Path PREVIOUS = Path.of("../worker/tests/fixtures/legacy")
        .toAbsolutePath()
        .normalize();

    @Test
    void workerDeclaringAnotherBaselineCannotClaimEvenOnEmptyInstallation() {
        UpgradeDeclarations catalog = new UpgradeDeclarations();
        catalog.load();
        assertEquals(true, catalog.compatible(null));
        assertEquals(true,
            catalog.compatible(catalog.extensionsSha256() + " " + catalog.contractsSha256()));
        UpgradeDeclarations.Loaded old = UpgradeDeclarations.load(PREVIOUS,
            null);
        assertEquals(false,
            catalog.compatible(old.extensionsSha256() + " " + old.contractsSha256()));
    }

    private Map<String, Contract> loadInstalled(String extra) {
        return UpgradeDeclarations.load(PREVIOUS, extra).contracts();
    }

    @Test
    void newInstallationHasNoBindingsButUpgradePreservesThem() throws IOException {
        assertEquals(0, UpgradeDeclarations.load(null, "").bindings().size());
        UpgradeDeclarations.Loaded loaded = UpgradeDeclarations.load(PREVIOUS,
            null);
        assertEquals(6, loaded.bindings().size());
        assertEquals(1, loaded.contracts().size());
        assertEquals(6,
            UpgradeDeclarations.load(null, PREVIOUS.toString())
                .bindings()
                .size());
        for (String file : List.of(CONTRACTS, EXTENSIONS, "baseline.json"))
            Files.copy(PREVIOUS.resolve(file), directory.resolve(file));
        Files.writeString(directory.resolve(CONTRACTS), "{}");
        assertThrows(ArtifactException.class, () ->
            UpgradeDeclarations.load(directory, null));
    }

    private static final String CONTRACTS = "upgrade-contracts.json";
    private static final String EXTENSIONS = "acceptance-extensions.json";
    private static final String PACKAGE = "archive-demo";

    @TempDir
    private Path temporary;

    private Path directory;
    private ObjectNode contracts;
    private ObjectNode extensions;
    private ObjectNode profile;

    @BeforeEach
    void declarations() throws IOException {
        directory = Files.createDirectory(temporary.toRealPath().resolve("trusted"));
        contracts = (ObjectNode) UpgradeArchive.JSON.readTree("""
            {
              "archive-demo": {
                "verifier": "fixture-v2",
                "migrations": "changes",
                "metadata": "meta.json",
                "policy": "gate.py",
                "receipt": "receipt.json",
                "inventory": "inventory.json",
                "kind": "upgrade-test",
                "checks": ["appendOnlySql"],
                "requirements": {"postgresMajor": 18},
                "dependency": "fixture-db>=1"
              }
            }
            """);
        extensions = UpgradeArchive.JSON.createObjectNode();
        profile = (ObjectNode) bundled(EXTENSIONS)
            .path("migrations")
            .elements()
            .next();
        profile.put("postgresMajor", 18);
        profile.putObject("sourceChecks").put("platform", "linux/arm64");
        profile
            .putObject("journal")
            .put("path", "records/ledger.json")
            .put("entries", "rows")
            .put("name", "script")
            .put("index", "position")
            .put("time", "stamp")
            .put("suffix", ".ddl");
        extensions.putObject("migrations").set("fixture-v2", profile);
    }

    @Test
    void acceptsAdditionalPackageWithDifferentJournalAndArchitecture() throws IOException {
        write();
        Map<String, Contract> resolved = loadInstalled(directory.toString());
        Map<String, Contract> defaults = loadInstalled("");
        defaults.forEach((name, contract) ->
            assertEquals(contract, resolved.get(name)));
        assertEquals(defaults.size() + 1, resolved.size());
        Contract contract = resolved.get(PACKAGE);
        Evidence current = read(contract, "armv8", ".ddl", false);
        assertEquals("step", current.ledger().getFirst().tag());
        assertEquals(8, current.ledger().getFirst().timestamp());
        assertEquals(current.ledger(),
            read(contract, "armv8", ".ddl", true).ledger());
        assertThrows(IOException.class, () ->
            read(contract, "x86_64", ".ddl", false));
        assertThrows(IOException.class, () ->
            read(contract, "noarch", ".ddl", false));
        assertThrows(IOException.class, () ->
            read(contract, "armv8", ".sql", false));
    }

    @Test
    void repeatedBuiltinsMustBeIdentical() throws IOException {
        contracts = bundled(CONTRACTS);
        extensions = bundled(EXTENSIONS);
        write();
        assertEquals(loadInstalled(null), loadInstalled(directory.toString()));
        String key = contracts.fieldNames().next();
        ((ObjectNode) contracts.path(key)).put("dependency", "unrelated");
        write();
        invalid(directory);
        contracts.putNull(key);
        write();
        invalid(directory);
    }

    @ParameterizedTest
    @ValueSource(strings = { "profiles", "bindings", "migrations" })
    void cannotOverrideBuiltins(String group) throws IOException {
        ObjectNode entries = (ObjectNode) bundled(EXTENSIONS).path(group);
        extensions.putObject(group).putNull(entries.fieldNames().next());
        write();
        invalid(directory);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "missing",
            "mismatch",
            "requirement",
            "unknownCheck",
            "unverified",
            "path",
            "traversal",
            "suffix",
            "duplicate",
            "platform",
            "group",
            "binding",
            "shadow",
            "overlap",
        })
    void invalidDeclarationPreventsStartup(String fault) throws IOException {
        ObjectNode journal = (ObjectNode) profile.path("journal");
        ObjectNode contract = (ObjectNode) contracts.path(PACKAGE);
        switch (fault) {
            case "missing" -> contract.put("verifier", "unknown");
            case "mismatch" -> profile.put("postgresMajor", 20);
            case "unknownCheck" -> contract
                .putArray("checks")
                .add("unverified");
            case "unverified" -> {
                profile.put("custom", true);
                ((ObjectNode) contract.path("requirements")).put("custom",
                    true);
            }
            case "requirement" -> ((ObjectNode) contract.path("requirements")).put("other", "unchecked");
            case "path" -> journal.put("path", "/outside");
            case "traversal" -> journal.put("path", "meta/../ledger");
            case "suffix" -> journal.put("suffix", ".sql/extra");
            case "duplicate" -> journal.put("name", "position");
            case "platform" -> profile
                .putObject("sourceChecks")
                .put("platform", "invalid");
            case "group" -> extensions.putObject("unknown");
            case "binding" -> extensions
                .putObject("bindings")
                .put(PACKAGE, "missing");
            case "shadow" -> contract.put("platform", "linux/amd64");
            case "overlap" -> contract.put("policy", "changes/overlap");
            default -> throw new AssertionError(fault);
        }
        write();
        invalid(directory);
    }

    @Test
    void aPackageCannotSelectTwoVerificationMethods() throws IOException {
        JsonNode existing = bundled(EXTENSIONS);
        String name = existing.path("profiles").fieldNames().next();
        extensions.putObject("bindings").put(PACKAGE, name);
        write();
        invalid(directory);

        String packaged = existing.path("bindings").fieldNames().next();
        contracts.set(packaged, contracts.remove(PACKAGE));
        extensions.remove("bindings");
        write();
        invalid(directory);
    }

    @Test
    void allowsAdditionalExerciseAndRejectsMissingOrInconsistentAssociations() throws IOException {
        ObjectNode app = extensions.putObject("profiles").putObject("service");
        app.put("phase", "verify")
            .put("runtime", "unix-user")
            .put("platform", "linux/arm64")
            .putObject("postgres")
            .put("major", 18);
        extensions.putObject("bindings").put("db-demo", "service");
        write();
        assertEquals("linux/arm64",
            loadInstalled(directory.toString()).get(PACKAGE).platform());
        app.put("runtime", "standard");
        write();
        invalid(directory);
        app.put("runtime", "unix-user").put("platform", "invalid");
        write();
        invalid(directory);
        app.put("platform", "linux/arm64").put("module", "untrusted");
        write();
        invalid(directory);
        app.remove("module");
        app.putObject("aliases").put("bin/node", "node");
        write();
        invalid(directory);
        app.remove("aliases");
        app.remove("postgres");
        write();
        invalid(directory);
    }

    @Test
    void neverFallsBackOnPartialOrMalformedFiles() throws IOException {
        invalid(Path.of("relative"));
        invalid(directory);
        Files.writeString(directory.resolve(CONTRACTS), "{}");
        invalid(directory);
        Files.writeString(directory.resolve(EXTENSIONS),
            "{\"bindings\":{},\"bindings\":{}}");
        invalid(directory);
        Files.writeString(directory.resolve(EXTENSIONS), "{} {}");
        invalid(directory);
        Files.writeString(directory.resolve(EXTENSIONS), "null");
        invalid(directory);
    }

    @Test
    void rejectsSymbolicLinksToFilesAndDirectories() throws IOException {
        write();
        invalid(Files.createSymbolicLink(temporary.resolve("indirect"), directory));
        Path root = Files.createSymbolicLink(temporary.resolve("alias"),
            directory.getParent());
        invalid(root.resolve(directory.getFileName()));
        Path file = directory.resolve(EXTENSIONS);
        Path moved = Files.move(file, directory.resolve("other.json"));
        Files.createSymbolicLink(file, moved);
        invalid(directory);
    }

    private void invalid(Path path) {
        ArtifactException error = assertThrows(ArtifactException.class, () ->
            loadInstalled(path.toString()));
        assertEquals(ArtifactErrorCode.SPK_UPGRADE_CONTRACT_INVALID.getCode(),
            error.getErrorCode());
    }

    private ObjectNode bundled(String file) throws IOException {
        try (InputStream input = Files.newInputStream(PREVIOUS.resolve(file))) {
            return (ObjectNode) UpgradeArchive.JSON.readTree(input);
        }
    }

    private void write() throws IOException {
        Files.write(directory.resolve(CONTRACTS),
            UpgradeArchive.JSON.writeValueAsBytes(contracts));
        Files.write(directory.resolve(EXTENSIONS),
            UpgradeArchive.JSON.writeValueAsBytes(extensions));
    }

    private Evidence read(Contract contract,
        String architecture,
        String suffix,
        boolean baseline) throws IOException {
        Map<String, byte[]> files = new TreeMap<>();
        files.put("changes/step" + suffix, "SELECT 1".getBytes(UTF_8));
        files.put("changes/records/ledger.json",
            """
            {"rows":[{"script":"step","stamp":8,"position":0}]}
            """.getBytes(UTF_8));
        MessageDigest fingerprint = DigestUtils.getSha256Digest();
        files.forEach((name, data) -> {
            fingerprint.update(name.getBytes(UTF_8));
            fingerprint.update((byte) 0);
            fingerprint.update(DigestUtils.sha256(data));
        });
        files.put("gate.py", "# fixture".getBytes(UTF_8));
        ObjectNode manifest = UpgradeArchive.JSON.createObjectNode();
        ObjectNode entries = manifest.putObject("files");
        files.forEach((name, data) ->
            entries
                .putObject(name)
                .put("bytes", data.length)
                .put("sha256", DigestUtils.sha256Hex(data))
                .put("executable", false));
        files.put("inventory.json",
            UpgradeArchive.JSON.writeValueAsBytes(manifest));
        JsonNode metadata = UpgradeArchive.JSON.createObjectNode()
            .put("packageVersion", "1.0-1")
            .put("sourceCommit", "a".repeat(40))
            .put("schemaUpgradePolicySha256",
                DigestUtils.sha256Hex(files.get("gate.py")))
            .put("payloadInventorySha256",
                DigestUtils.sha256Hex(files.get("inventory.json")))
            .put("applicationMigrationSha256",
                HexFormat.of().formatHex(fingerprint.digest()));
        files.put("meta.json", UpgradeArchive.JSON.writeValueAsBytes(metadata));
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        try (TarArchiveOutputStream archive = new TarArchiveOutputStream(new GZIPOutputStream(payload))) {
            for (Map.Entry<String, byte[]> file : files.entrySet()) {
                entry(archive, file.getKey(), file.getValue());
            }
        }
        String info = """
        package="archive-demo"
        version="1.0-1"
        arch="%s"
        os_min_ver="7.0-40000"
        install_dep_packages="fixture-db>=1"
        """.formatted(architecture);
        ByteArrayOutputStream spk = new ByteArrayOutputStream();
        try (TarArchiveOutputStream archive = new TarArchiveOutputStream(spk)) {
            entry(archive, "INFO", info.getBytes(UTF_8));
            entry(archive, "package.tgz", payload.toByteArray());
        }
        byte[] bytes = spk.toByteArray();
        Identity key = new Identity(PACKAGE,
            "1.0-1",
            architecture,
            DigestUtils.sha256Hex(bytes),
            baseline);
        return new UpgradeArchive(contract, key).read(new ByteArrayInputStream(bytes));
    }

    private void entry(TarArchiveOutputStream archive,
        String name,
        byte[] bytes) throws IOException {
        TarArchiveEntry entry = new TarArchiveEntry(name);
        entry.setSize(bytes.length);
        archive.putArchiveEntry(entry);
        archive.write(bytes);
        archive.closeArchiveEntry();
    }
}
