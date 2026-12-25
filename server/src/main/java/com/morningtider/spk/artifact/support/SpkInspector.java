package com.morningtider.spk.artifact.support;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream;
import org.apache.commons.io.input.CloseShieldInputStream;

/**
 * 普通 TAR 格式 SPK 检查器，不执行安装包内脚本。
 */
public final class SpkInspector {

    private static final Pattern FIELD = Pattern.compile("^([A-Za-z][A-Za-z0-9_]*)\\s*=\\s*([\"'])(.*?)\\2\\s*$");
    private static final Pattern DOUBLE_QUOTED_ESCAPE = Pattern.compile("\\\\([\\\\\"$`])");

    private static final long PNG_SIGNATURE = 0x89504e470d0a1a0aL;
    private static final int PNG_IHDR = 0x49484452;
    private static final int MAX_ICON_BYTES = 256 * 1024;
    private static final int MAX_CONFIGURATION_BYTES = 65536;
    private static final int MAX_UPGRADE_SCRIPT_BYTES = 1024 * 1024;
    private static final String DATABASE_MARKER = "\n# SSPKS-DATABASE-V1\n";
    private static final String RESOURCE_PATH = "conf/resource";
    private static final String PACKAGE_DEPENDENCIES_PATH = "conf/PKG_DEPS";
    private static final Pattern CONTAINER_INFO_DEPENDENCY = Pattern.compile("^[ \\t]*install_dep_packages[ \\t]*=[^\\r\\n]*\\b(?:ContainerManager|Docker)\\b",
        Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
    private static final Pattern CONTAINER_DEPENDENCY_SECTION = Pattern.compile("^[ \\t]*\\[[ \\t]*(?:Docker|ContainerManager)[ \\t]*\\]",
        Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
    private static final byte[] EMPTY_TAR_RECORD = new byte[512];
    private static final JsonMapper RESOURCE_JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build();

    /**
     * 按原始 INFO 检查容器依赖声明，包括重复出现的依赖字段。
     *
     * @param info 安装包 INFO 原文
     * @return 含 Docker 或 Container Manager 套件依赖时返回真
     */
    public static boolean hasContainerInfoDependency(String info) {
        return CONTAINER_INFO_DEPENDENCY.matcher(info).find();
    }

    /**
     * 按设备验收脚本的规则读取升级助手标记。调用方保留流的所有权，可复用同一文件发送套件。
     *
     * @param archive 已通过基础校验、位于起始位置的 SPK 归档
     * @return 套件要求数据库样本验收时返回真
     * @throws IOException 归档无法读取或升级助手存在歧义时抛出
     */
    public static boolean requiresDatabaseVerification(InputStream archive) throws IOException {
        boolean found = false;
        boolean required = false;
        int entries = 0;
        try (TarArchiveInputStream tar = new TarArchiveInputStream(CloseShieldInputStream.wrap(archive))) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextEntry()) != null) {
                if (++entries > 10000) throw new InvalidSpkException("归档条目过多");
                if (!"scripts/sspks-upgrade".equals(Path.of(entry.getName()).normalize().toString())) {
                    continue;
                }
                if (found ||
                    !entry.isFile() ||
                    entry.isLink() ||
                    entry.isSymbolicLink() ||
                    entry.getSize() <= 0 ||
                    entry.getSize() > MAX_UPGRADE_SCRIPT_BYTES) {
                    throw new InvalidSpkException("套件升级助手无效或重复");
                }
                found = true;
                byte[] content = tar.readNBytes((int) entry.getSize());
                if (content.length != entry.getSize()) throw new InvalidSpkException("套件升级助手不完整");
                required = new String(content,
                    StandardCharsets.ISO_8859_1).contains(DATABASE_MARKER);
            }
        }
        return required;
    }

    /**
     * 检查 DSM 资源声明及独立的套件依赖文件是否要求容器运行。
     *
     * @param file 已完成归档路径检查的安装包
     * @return 含 Docker 项目声明或容器套件依赖时返回真
     * @throws IOException 无法读取归档或 DSM 配置时抛出
     */
    public static boolean hasContainerConfiguration(Path file) throws IOException {
        return inspectDsmConfiguration(file).requiresContainer();
    }

    /**
     * 读取 DSM 依赖文件并检查声明的容器资源。
     *
     * @param file 已完成归档路径检查的安装包
     * @return 套件依赖文件内容及容器声明
     * @throws IOException 无法读取归档或 DSM 配置时抛出
     */
    public static DsmConfiguration inspectDsmConfiguration(Path file) throws IOException {
        Set<String> seen = new HashSet<>();
        String dependencies = null;
        boolean dockerProject = false;
        try (TarArchiveInputStream tar = new TarArchiveInputStream(Files.newInputStream(file))) {
            for (TarArchiveEntry entry;
                (entry = tar.getNextEntry()) != null;

            ) {
                String name = Path.of(entry.getName()).normalize().toString();
                if (!RESOURCE_PATH.equals(name) &&
                    !PACKAGE_DEPENDENCIES_PATH.equals(name)) {
                    continue;
                }
                if (!seen.add(name) ||
                    !entry.isFile() ||
                    entry.getSize() > MAX_CONFIGURATION_BYTES) {
                    throw new InvalidSpkException("DSM 配置无效: " + name);
                }
                byte[] content = tar.readNBytes((int) entry.getSize());
                if (RESOURCE_PATH.equals(name)) {
                    dockerProject = hasDockerProject(content);
                } else {
                    dependencies = StandardCharsets.UTF_8.newDecoder()
                        .decode(ByteBuffer.wrap(content))
                        .toString();
                    if (dependencies.startsWith("\uFEFF")) {
                        dependencies = dependencies.substring(1);
                    }
                }
            }
        }
        boolean containerDependency =
            dependencies != null &&
            CONTAINER_DEPENDENCY_SECTION.matcher(dependencies).find();
        return new DsmConfiguration(dependencies,
            dockerProject || containerDependency);
    }

    /**
     * 已检查的 DSM 依赖文件文本及容器声明。
     */
    public record DsmConfiguration(String dependencies,
        boolean requiresContainer) {}

    private static boolean hasDockerProject(byte[] content) throws IOException {
        JsonNode resource = RESOURCE_JSON.readTree(content);
        if (resource == null || !resource.isObject()) {
            throw new InvalidSpkException("DSM 资源声明无效");
        }
        return resource.has("docker-project");
    }

    /**
     * 从 SPK 读取有限大小的根目录 PNG 图标。
     *
     * @param file 已通过格式校验的安装包
     * @return 合规图标字节，无图标时返回空
     * @throws IOException 读取归档失败时抛出
     */
    public static byte[] readIcon(Path file) throws IOException {
        byte[] fallback = null;
        try (TarArchiveInputStream tar = new TarArchiveInputStream(Files.newInputStream(file))) {
            TarArchiveEntry entry;
            for (int count = 0;
                count < 10000 && (entry = tar.getNextEntry()) != null;
                count++) {
                String name = entry.getName().replaceFirst("^([.]/)+", "");
                boolean large = name.equals("PACKAGE_ICON_256.PNG");
                if ((!large && !name.equals("PACKAGE_ICON.PNG")) ||
                    !entry.isFile() ||
                    entry.isLink() ||
                    entry.isSymbolicLink() ||
                    entry.getSize() < 33 ||
                    entry.getSize() > MAX_ICON_BYTES) {
                    continue;
                }
                byte[] bytes = tar.readNBytes((int) entry.getSize());
                if (bytes.length == entry.getSize() && isPackagePng(bytes)) {
                    if (large) {
                        return bytes;
                    }
                    fallback = bytes;
                }
            }
        }
        return fallback;
    }

    private static boolean isPackagePng(byte[] bytes) {
        ByteBuffer header = ByteBuffer.wrap(bytes);
        if (header.getLong() != PNG_SIGNATURE ||
            header.getInt() != 13 ||
            header.getInt() != PNG_IHDR) {
            return false;
        }
        int width = header.getInt();
        int height = header.getInt();
        return width > 0 && width <= 512 && height > 0 && height <= 512;
    }

    /**
     * 读取安装包声明并拒绝路径逃逸及不兼容架构。
     *
     * @param file 待检查的 SPK 文件路径
     * @return 从 INFO 读取并校验的套件元数据
     * @throws IOException 文件不可读或归档读取失败时抛出
     * @throws InvalidSpkException 安装包不符合格式或兼容要求时抛出
     */
    public static Map<String, String> inspect(Path file) throws IOException {
        return inspectPackageInfo(file).fields();
    }

    /**
     * 读取与解析同一份 INFO，供构建产物核对已审批的套件声明。
     *
     * @param file 待检查的 SPK 文件路径
     * @return 原始 INFO 字节及解析字段
     * @throws IOException 文件无法读取或安装包格式无效
     */
    public static PackageInfo inspectPackageInfo(Path file) throws IOException {
        return inspectPackageInfo(file, false);
    }

    /**
     * 入库前读取 INFO 并验证应用归档内容及压缩校验值。
     *
     * @param file 待入库的临时 SPK 文件
     * @return 原始 INFO 字节及解析字段
     * @throws IOException 无法读取安装包或应用归档格式无效时抛出
     */
    public static PackageInfo inspectForStorage(Path file) throws IOException {
        return inspectPackageInfo(file, true);
    }

    private static PackageInfo inspectPackageInfo(Path file,
        boolean verifyPayload) throws IOException {
        PackageInfo info = null;
        boolean payload = false;
        int entries = 0;
        try (TarArchiveInputStream tar = new TarArchiveInputStream(Files.newInputStream(file))) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextEntry()) != null) {
                if (++entries > 10000) throw new InvalidSpkException("归档条目过多");
                String name = entry.getName();
                Path path = Path.of(name).normalize();
                if (path.isAbsolute() ||
                    path.startsWith("..") ||
                    entry.isSymbolicLink() ||
                    entry.isLink()) throw new InvalidSpkException("归档包含不安全路径或链接");
                if (path.toString().equals("package.tgz")) {
                    if (payload || !entry.isFile() || entry.getSize() <= 0) {
                        throw new InvalidSpkException("package.tgz 无效");
                    }
                    if (verifyPayload) {
                        validatePayload(tar);
                    }
                    payload = true;
                }
                if (path.toString().equals("INFO")) {
                    if (info != null ||
                        !entry.isFile() ||
                        entry.getSize() > 65536) throw new InvalidSpkException("INFO 无效");
                    byte[] content = tar.readNBytes((int) entry.getSize());
                    info = new PackageInfo(content,
                        inspectInfo(new String(content, StandardCharsets.UTF_8)));
                }
            }
        }
        if (info == null) throw new InvalidSpkException("缺少 SPK 字段: package");
        if (!payload) throw new InvalidSpkException("缺少 package.tgz");
        return info;
    }

    private static void validatePayload(TarArchiveInputStream spk) throws IOException {
        try (BufferedInputStream compressed = new BufferedInputStream(CloseShieldInputStream.wrap(spk));
            BufferedInputStream payload = new BufferedInputStream(decompressPayload(compressed))) {
            payload.mark(EMPTY_TAR_RECORD.length);
            byte[] header = payload.readNBytes(EMPTY_TAR_RECORD.length);
            if (Arrays.equals(header, EMPTY_TAR_RECORD)) {
                if (!Arrays.equals(payload.readNBytes(EMPTY_TAR_RECORD.length),
                        EMPTY_TAR_RECORD)) {
                    throw new InvalidSpkException("package.tgz 缺少 TAR 结束记录");
                }
                payload.transferTo(OutputStream.nullOutputStream());
                return;
            }
            if (header.length != EMPTY_TAR_RECORD.length) {
                throw new InvalidSpkException("package.tgz 缺少 TAR 文件头");
            }
            payload.reset();
            try (TarArchiveInputStream tar = new TarArchiveInputStream(payload)) {
                TarArchiveEntry entry;
                while ((entry = tar.getNextEntry()) != null) {
                    if (!entry.isCheckSumOK()) {
                        throw new InvalidSpkException("package.tgz 包含无效的 TAR 文件头");
                    }
                }
                // TAR 结束后继续读取，校验 gzip 或 XZ 的压缩尾部。
                payload.transferTo(OutputStream.nullOutputStream());
            }
        }
    }

    private static InputStream decompressPayload(BufferedInputStream compressed) throws IOException {
        compressed.mark(6);
        byte[] signature = compressed.readNBytes(6);
        compressed.reset();
        if (XZCompressorInputStream.matches(signature, signature.length)) {
            return XZCompressorInputStream.builder()
                .setInputStream(compressed)
                .setDecompressConcatenated(true)
                .get();
        }
        return GzipCompressorInputStream.builder()
            .setInputStream(compressed)
            .setDecompressConcatenated(true)
            .get();
    }

    /**
     * 已检查的 INFO 原始数据及字段。
     */
    public record PackageInfo(byte[] content, Map<String, String> fields) {}

    /**
     * 解析并校验流水线或交付包中的 INFO 内容。
     *
     * @param content 套件 INFO 文本
     * @return 套件元数据
     * @throws InvalidSpkException INFO 缺少必填字段或不兼容目标架构
     */
    public static Map<String, String> inspectInfo(String content) throws InvalidSpkException {
        Map<String, String> info = new LinkedHashMap<>();
        for (String line : content.split("\\R")) {
            Matcher matcher = FIELD.matcher(line.strip());
            if (matcher.matches()) {
                String value = matcher.group(3);
                if (matcher.group(2).equals("\"")) {
                    value = DOUBLE_QUOTED_ESCAPE.matcher(value).replaceAll("$1");
                }
                info.put(matcher.group(1), value);
            }
        }
        for (String key : List.of("package", "version", "arch"))
            if (info.getOrDefault(key, "").isBlank()) throw new InvalidSpkException("缺少 SPK 字段: " + key);
        if (!info.get("package").matches("[A-Za-z0-9_.-]{1,128}")) throw new InvalidSpkException("包标识无效");
        if (!SpkArchitecture.supported(info.get("arch"))) throw new InvalidSpkException("不支持该 SPK 架构");
        return info;
    }
}
