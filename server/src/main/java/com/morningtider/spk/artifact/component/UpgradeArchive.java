package com.morningtider.spk.artifact.component;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.morningtider.spk.artifact.component.SpkUpgradeRelease.Contract;
import com.morningtider.spk.artifact.component.SpkUpgradeRelease.Evidence;
import com.morningtider.spk.artifact.component.SpkUpgradeRelease.Identity;
import com.morningtider.spk.artifact.component.SpkUpgradeRelease.Journal;
import com.morningtider.spk.artifact.component.SpkUpgradeRelease.Migration;
import com.morningtider.spk.artifact.component.SpkUpgradeRelease.Run;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.support.SpkArchitecture;
import com.morningtider.spk.artifact.support.SpkInspector;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream;
import org.apache.commons.io.input.CloseShieldInputStream;

/**
 * 只读解析最终 SPK。不解包到文件系统、不执行脚本，限制归档头、展开字节数及清单规模。
 */
final class UpgradeArchive {

    static final long MAX_BYTES = 4L << 30;
    static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder()
                    .maxNestingDepth(24)
                    .maxStringLength(16384)
                    .build())
            .build())
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build();
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final HexFormat HEX = HexFormat.of();
    private final Contract contract;
    private final Identity key;
    private final Map<String, Item> files = new HashMap<>();
    private final Map<String, Item> inventory = new HashMap<>();
    // 与逐路径分量排序的迁移指纹算法保持一致。
    private final Map<String, String> migrations = new TreeMap<>((a, b) ->
        Arrays.compare(a.split("/"), b.split("/")));
    private JsonNode metadata;
    private JsonNode journal;
    private byte[] receipt;
    private String inventoryDigest;
    private int namesRemaining = 24 * 1024 * 1024;

    UpgradeArchive(Contract contract, Identity key) {
        this.contract = contract;
        this.key = key;
    }

    Evidence read(InputStream input) throws IOException {
        DigestInputStream raw = new DigestInputStream(input,
            DigestUtils.getSha256Digest());
        Budget budget = new Budget(raw);
        boolean info = false;
        boolean payload = false;
        try (TarArchiveInputStream tar = new TarArchiveInputStream(budget)) {
            for (TarArchiveEntry member;
                (member = budget.next(tar)) != null;

            ) {
                String name = path(member);
                if (member.isDirectory()) continue;
                check(regular(member));
                if ("INFO".equals(name)) {
                    check(!info);
                    checkInfo(new String(small(tar, member), StandardCharsets.UTF_8));
                    info = true;
                } else if ("package.tgz".equals(name)) {
                    check(!payload);
                    try (BufferedInputStream compressed =
                            new BufferedInputStream(CloseShieldInputStream.wrap(tar));
                        InputStream expanded = decompress(compressed)) {
                        readPayload(expanded);
                    }
                    payload = true;
                } else {
                    tar.skipNBytes(member.getSize());
                }
            }
            budget.finish();
        }
        check(info &&
                payload &&
                key.sha().equals(HEX.formatHex(raw.getMessageDigest().digest())));
        return evidence();
    }

    private void checkInfo(String content) throws IOException {
        Map<String, String> info = SpkInspector.inspectInfo(content);
        check(key.packageId().equals(info.get("package")) &&
                key.version().equals(info.get("version")) &&
                key.arch().equals(info.get("arch")) &&
                !SpkArchitecture.accepts(key.arch(), "noarch") &&
                contract
                    .platform()
                    .equals(SpkArchitecture.buildPlatform(key.arch())));
        if (!key.baseline()) {
            check(contract
                    .dependency()
                    .equals(info.get("install_dep_packages")) &&
                    content
                        .lines()
                        .filter(line ->
                            line.strip().matches("install_dep_packages\\s*=.*"))
                        .count() == 1);
        }
    }

    private InputStream decompress(BufferedInputStream compressed) throws IOException {
        compressed.mark(6);
        byte[] signature = compressed.readNBytes(6);
        compressed.reset();
        if (XZCompressorInputStream.matches(signature, signature.length)) {
            return XZCompressorInputStream.builder()
                .setInputStream(compressed)
                .setDecompressConcatenated(true)
                .setMemoryLimitKiB(65536)
                .get();
        }
        return GzipCompressorInputStream.builder()
            .setInputStream(compressed)
            .setDecompressConcatenated(true)
            .get();
    }

    private void readPayload(InputStream input) throws IOException {
        Budget budget = new Budget(input);
        Set<String> seen = new HashSet<>();
        try (TarArchiveInputStream tar = new TarArchiveInputStream(budget)) {
            for (TarArchiveEntry member;
                (member = budget.next(tar)) != null;

            ) {
                String name = path(member);
                check(seen.add(name));
                if (member.isDirectory()) {
                    check(!reserved(name) && member.getSize() == 0);
                    continue;
                }
                boolean migration = name.startsWith(contract.migrations() + "/");
                if (member.isSymbolicLink()) {
                    String link = member.getLinkName();
                    check(member.getSize() == 0 &&
                            !migration &&
                            !reserved(name) &&
                            !link.isBlank() &&
                            link.length() <= 1024 &&
                            !link.chars().anyMatch(Character::isISOControl) &&
                            !Path.of(link).isAbsolute() &&
                            !Path.of(name)
                                .resolveSibling(link)
                                .normalize()
                                .startsWith(".."));
                    files.put(name, new Item(null, 0, false, link));
                    continue;
                }
                check(regular(member));
                if (name.equals(contract.metadata())) {
                    metadata = JSON.readTree(small(tar, member));
                } else if (key.baseline() &&
                    (name.equals(contract.receipt()) ||
                        name.equals(contract.inventory()))) {
                    tar.skipNBytes(member.getSize());
                } else if (name.equals(contract.receipt())) {
                    receipt = small(tar, member);
                } else if (name.equals(contract.inventory())) {
                    check(member.getSize() <= 48L * 1024 * 1024);
                    inventoryDigest = readInventory(tar);
                } else {
                    String digest;
                    if (name.equals(contract.migrations() +
                                "/" +
                                contract.journal().path())) {
                        byte[] bytes = small(tar, member);
                        journal = JSON.readTree(bytes);
                        digest = DigestUtils.sha256Hex(bytes);
                    } else {
                        digest = DigestUtils.sha256Hex(tar);
                    }
                    files.put(name,
                        new Item(digest,
                            member.getSize(),
                            (member.getMode() & 0111) != 0,
                            null));
                    if (migration) migrations.put(name, digest);
                }
            }
            budget.finish();
        }
        // 目录不能被同一归档内的链接或文件替换，包括先列子文件、后列父链接的情况。
        for (String name : seen) {
            for (Path parent = Path.of(name).getParent();
                parent != null;
                parent = parent.getParent()) {
                check(!files.containsKey(parent.toString()) &&
                        !reserved(parent.toString()));
            }
        }
    }

    private boolean reserved(String name) {
        return (name.equals(contract.metadata()) ||
            name.equals(contract.receipt()) ||
            name.equals(contract.inventory()) ||
            name.equals(contract.policy()));
    }

    private String readInventory(InputStream input) throws IOException {
        DigestInputStream digest = new DigestInputStream(CloseShieldInputStream.wrap(input),
            DigestUtils.getSha256Digest());
        try (JsonParser parser = JSON.createParser(digest)) {
            check(parser.nextToken() == JsonToken.START_OBJECT &&
                    "files".equals(parser.nextFieldName()) &&
                    parser.nextToken() == JsonToken.START_OBJECT);
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                String name = parser.currentName();
                check(inventory.size() < 150000 &&
                        name.length() <= 1024 &&
                        parser.nextToken() == JsonToken.START_OBJECT);
                String hash = null;
                String link = null;
                long size = -1;
                Boolean executable = null;
                while (parser.nextToken() == JsonToken.FIELD_NAME) {
                    String field = parser.currentName();
                    JsonToken value = parser.nextToken();
                    switch (field) {
                        case "sha256" -> {
                            check(value == JsonToken.VALUE_STRING &&
                                    SHA256.matcher(parser.getText()).matches());
                            hash = parser.getText();
                        }
                        case "bytes" -> {
                            check(value == JsonToken.VALUE_NUMBER_INT);
                            size = parser.getLongValue();
                        }
                        case "executable" -> {
                            check(value.isBoolean());
                            executable = parser.getBooleanValue();
                        }
                        case "link" -> {
                            check(value == JsonToken.VALUE_STRING &&
                                    parser.getTextLength() <= 1024);
                            link = parser.getText();
                        }
                        default -> throw new IOException("未知载荷清单字段");
                    }
                }
                check(parser.currentToken() == JsonToken.END_OBJECT);
                if (link == null) {
                    check(hash != null && size >= 0 && executable != null);
                    inventory.put(name, new Item(hash, size, executable, null));
                } else {
                    check(hash == null && executable == null && size == -1);
                    inventory.put(name, new Item(null, 0, false, link));
                }
            }
            check(parser.currentToken() == JsonToken.END_OBJECT &&
                    parser.nextToken() == JsonToken.END_OBJECT &&
                    parser.nextToken() == null);
        }
        return HEX.formatHex(digest.getMessageDigest().digest());
    }

    private Evidence evidence() throws IOException {
        check(metadata != null && metadata.isObject() && !migrations.isEmpty());
        MessageDigest digest = DigestUtils.getSha256Digest();
        migrations.forEach((name, hash) -> {
            digest.update(name.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(HEX.parseHex(hash));
        });
        String migration = HEX.formatHex(digest.digest());
        check(migration.equals(metadata.path("applicationMigrationSha256").textValue()));
        List<Migration> ledger = ledger();
        String commit = metadata.path("sourceCommit").textValue();
        check(commit != null &&
                commit.matches("[0-9a-f]{40}") &&
                key
                    .version()
                    .equals(metadata.path("packageVersion").textValue()));
        if (key.baseline()) return new Evidence(migration,
            commit,
            ledger,
            Map.of(),
            previousFilesDigest());

        Item policy = files.get(contract.policy());
        check(policy != null &&
                policy.bytes() > 0 &&
                policy
                    .sha256()
                    .equals(metadata.path("schemaUpgradePolicySha256").textValue()) &&
                inventoryDigest != null &&
                inventoryDigest.equals(metadata.path("payloadInventorySha256").textValue()) &&
                inventory.equals(files));
        if (receipt == null && !metadata.has("schemaUpgradeAcceptanceSha256")) {
            return new Evidence(migration, commit, ledger, Map.of(), null);
        }
        if (receipt == null ||
            !DigestUtils.sha256Hex(receipt).equals(metadata.path("schemaUpgradeAcceptanceSha256").textValue())) {
            throw invalidReceipt();
        }
        return new Evidence(migration,
            commit,
            ledger,
            reviewed(JSON.readTree(receipt)),
            null);
    }

    private List<Migration> ledger() throws IOException {
        Journal columns = contract.journal();
        check(journal != null &&
                journal.path(columns.entries()).isArray() &&
                !journal.path(columns.entries()).isEmpty());
        List<Migration> rows = new ArrayList<>();
        Set<String> tags = new HashSet<>();
        long previousIndex = -1;
        long previousTime = -1;
        for (JsonNode row : journal.path(columns.entries())) {
            String tag = row.path(columns.name()).textValue();
            JsonNode when = row.path(columns.time());
            JsonNode index = row.path(columns.index());
            check(tag != null &&
                    tag.matches("[A-Za-z0-9_-]{1,240}") &&
                    tags.add(tag) &&
                    when.isIntegralNumber() &&
                    when.canConvertToLong() &&
                    when.longValue() > previousTime &&
                    index.isIntegralNumber() &&
                    index.canConvertToLong() &&
                    index.longValue() > previousIndex);
            String hash = migrations.get(contract.migrations() + "/" + tag + columns.suffix());
            check(hash != null);
            previousIndex = index.longValue();
            previousTime = when.longValue();
            rows.add(new Migration(previousIndex, tag, previousTime, hash));
        }
        check(migrations
                .keySet()
                .stream()
                .filter(path -> path.endsWith(columns.suffix()))
                .count() == rows.size());
        return List.copyOf(rows);
    }

    private Map<String, Run> reviewed(JsonNode report) {
        JsonNode checks = report.path("checks");
        JsonNode previous = report.path("allowedPreviousMigrationSha256");
        JsonNode counts = report.path("previousMigrationCounts");
        if (!contract.kind().equals(report.path("kind").textValue()) ||
            !report.path("passed").isBoolean() ||
            !report.path("passed").booleanValue() ||
            !checks.isObject() ||
            !previous.isArray() ||
            previous.isEmpty() ||
            !counts.isObject() ||
            counts.size() != previous.size()) {
            throw invalidReceipt();
        }
        for (String field : Set.of("sourceCommit",
            "packageVersion",
            "applicationMigrationSha256",
            "payloadInventorySha256")) {
            if (!metadata.path(field).equals(report.path(field))) throw invalidReceipt();
        }
        for (Map.Entry<String, JsonNode> expected : contract
            .requirements()
            .entrySet()) {
            if (!expected.getValue().equals(report.path(expected.getKey()))) throw invalidReceipt();
        }
        for (String required : contract.checks()) {
            if (!checks.has(required)) throw invalidReceipt();
        }
        for (JsonNode check : checks) {
            if (!check.isBoolean() || !check.booleanValue()) throw invalidReceipt();
        }
        Set<String> allowed = new HashSet<>();
        for (JsonNode fingerprint : previous) {
            if (!fingerprint.isTextual() ||
                !SHA256.matcher(fingerprint.textValue()).matches()) throw invalidReceipt();
            JsonNode count = counts.path(fingerprint.textValue());
            if (!count.isIntegralNumber() ||
                !count.canConvertToInt() ||
                count.intValue() < 1 ||
                !allowed.add(fingerprint.textValue())) throw invalidReceipt();
        }
        JsonNode evidence = report.path("evidence");
        JsonNode runs = evidence.path("runs");
        if (!runs.isArray() || runs.size() != allowed.size()) throw invalidReceipt();
        for (String field : Set.of("pgImage", "runnerImage")) {
            if (!evidence.path(field).asText().matches("sha256:[0-9a-f]{64}")) throw invalidReceipt();
        }
        Map<String, Run> records = new HashMap<>();
        for (JsonNode run : runs) {
            String hash = run.path("previousMigrationSha256").textValue();
            JsonNode count = run.path("previousCount");
            JsonNode target = run.path("targetCount");
            JsonNode retry = run.path("interruptedRetry");
            if (!allowed.remove(hash) ||
                !counts.path(hash).equals(count) ||
                !target.isIntegralNumber() ||
                !target.canConvertToInt() ||
                !retry.isBoolean()) throw invalidReceipt();
            records.put(hash,
                new Run(run.path("previousVersion").textValue(),
                    run.path("previousSourceCommit").textValue(),
                    run.path("previousFilesSha256").textValue(),
                    count.intValue(),
                    target.intValue(),
                    retry.booleanValue()));
        }
        return Map.copyOf(records);
    }

    // 旧版没有随包清单。按受信验证器的 json.dumps(files, sort_keys=True) 逐条重建摘要。
    private String previousFilesDigest() {
        MessageDigest digest = DigestUtils.getSha256Digest();
        digest.update((byte) '{');
        boolean first = true;
        for (Map.Entry<String, Item> entry : new TreeMap<>(files).entrySet()) {
            Item item = entry.getValue();
            String value =
                item.link() != null
                    ? "{\"link\": " + quote(item.link()) + "}"
                    : "{\"bytes\": " +
                      item.bytes() +
                      ", \"executable\": " +
                      item.executable() +
                      ", \"sha256\": \"" +
                      item.sha256() +
                      "\"}";
            digest.update(((first ? "" : ", ") +
                    quote(entry.getKey()) +
                    ": " +
                    value).getBytes(StandardCharsets.US_ASCII));
            first = false;
        }
        digest.update((byte) '}');
        return HEX.formatHex(digest.digest());
    }

    private String quote(String name) {
        StringBuilder value = new StringBuilder("\"");
        for (int index = 0; index < name.length(); index++) {
            char ch = name.charAt(index);
            if (ch > 126) value.append("\\u").append(HEX.toHexDigits(ch));
            else {
                if (ch == '\\' || ch == '"') value.append('\\');
                value.append(ch);
            }
        }
        return value.append('"').toString();
    }

    private ArtifactException invalidReceipt() {
        return new ArtifactException(ArtifactErrorCode.SPK_UPGRADE_RECEIPT_INVALID);
    }

    private String path(TarArchiveEntry entry) throws IOException {
        String raw = entry.getName();
        namesRemaining -= raw.length();
        check(namesRemaining >= 0 &&
                raw.length() <= 1024 &&
                !raw.chars().anyMatch(Character::isISOControl));
        Path path = Path.of(raw);
        check(!path.isAbsolute() && path.getNameCount() <= 64);
        for (Path part : path) check(!"..".equals(part.toString()));
        String name = path.normalize().toString();
        check(!name.isEmpty() || entry.isDirectory());
        return name;
    }

    private boolean regular(TarArchiveEntry member) {
        return (member.isFile() &&
            (member.getLinkFlag() == 0 || member.getLinkFlag() == '0'));
    }

    private byte[] small(InputStream input,
        TarArchiveEntry entry) throws IOException {
        check(entry.getSize() > 0 && entry.getSize() <= 128 * 1024);
        byte[] bytes = input.readNBytes((int) entry.getSize());
        check(bytes.length == entry.getSize());
        return bytes;
    }

    private static void check(boolean condition) throws IOException {
        if (!condition) throw new IOException("升级材料或归档结构不符合声明");
    }

    private record Item(String sha256,
        long bytes,
        boolean executable,
        String link) {}

    /**
     * 单独限制扩展文件头，防止 TAR 在返回下一个条目前无限读取。跳过的数据也计入预算和摘要。
     */
    private static final class Budget extends InputStream {

        private final InputStream input;
        private long remaining = MAX_BYTES;
        private long section;
        private int count;

        Budget(InputStream input) {
            this.input = input;
        }

        TarArchiveEntry next(TarArchiveInputStream tar) throws IOException {
            section = 1024 * 1024;
            TarArchiveEntry entry = tar.getNextEntry();
            if (entry != null) {
                check(++count <= 150000 &&
                        entry.isCheckSumOK() &&
                        !entry.isSparse() &&
                        tar.canReadEntryData(entry) &&
                        entry.getSize() >= 0 &&
                        entry.getSize() <= remaining);
                section = entry.getSize();
            }
            return entry;
        }

        void finish() throws IOException {
            section = remaining;
            byte[] buffer = new byte[8192];
            for (int read; (read = read(buffer)) != -1; ) {
                for (int i = 0; i < read; i++) check(buffer[i] == 0);
            }
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : Byte.toUnsignedInt(one[0]);
        }

        @Override
        public int read(byte[] bytes,
            int offset,
            int length) throws IOException {
            long budget = Math.min(remaining, section);
            int count = input.read(bytes,
                offset,
                (int) Math.min(length, Math.max(1, budget)));
            check(count <= budget);
            if (count > 0) {
                remaining -= count;
                section -= count;
            }
            return count;
        }
    }
}
