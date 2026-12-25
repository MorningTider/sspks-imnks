package com.morningtider.spk.repository.component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.support.SpkInspector;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 保存 DSM 查询所需的 INFO 字段和 MD5。摘要、文件身份或状态时间发生变化时重新校验。
 */
@Component
public class DsmArtifactIndex {

    @Resource
    private ObjectMapper objectMapper;

    /**
     * 读取与当前文件匹配的索引，无法核实文件身份时重新计算摘要。
     *
     * @param file 已发布 SPK 的本地路径
     * @param sha256 数据库记录的 SPK 摘要
     * @return 安装包的 DSM 索引
     * @throws IOException 安装包已改变、无法读取或无法写入索引时抛出
     */
    public Entry read(Path file, String sha256) throws IOException {
        return read(file, sha256, true);
    }

    /**
     * 只读预览可复用已验证的缓存，缺失时从原始文件重建但不落盘。
     *
     * @param file 本地制品
     * @param sha256 已保存的 SHA-256
     * @param persist 是否允许写入索引
     * @return 对应制品的目录索引
     * @throws IOException 文件不可用或内容发生变化
     */
    public Entry read(Path file,
        String sha256,
        boolean persist) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(file,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile()) throw new IOException("SPK 不是常规文件");
        String identity = identity(file, attributes);
        String modifiedAt = attributes.lastModifiedTime().toString();
        Path index = file.resolveSibling(file.getFileName() + ".dsm-v1.json");
        if (identity != null &&
            Files.isRegularFile(index, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Entry entry = objectMapper.readValue(index.toFile(),
                    Entry.class);
                if (entry != null &&
                    identity.equals(entry.identity()) &&
                    sha256.equals(entry.sha256()) &&
                    modifiedAt.equals(entry.modifiedAt()) &&
                    entry.size() == attributes.size() &&
                    entry.info() != null &&
                    entry.iconAvailable() != null &&
                    entry.md5() != null &&
                    entry.md5().matches("[0-9a-f]{32}")) {
                    return entry;
                }
            } catch (IOException exception) {
                // 索引可由原始 SPK 重新生成。
            }
        }

        Map<String, String> info = SpkInspector.inspect(file);
        MessageDigest md5 = digest("MD5");
        MessageDigest sha = digest("SHA-256");
        try (DigestInputStream input = new DigestInputStream(new DigestInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS),
                    sha),
                md5)) {
            input.transferTo(OutputStream.nullOutputStream());
        }
        if (!sha256.equals(HexFormat.of().formatHex(sha.digest()))) {
            throw new IOException("SPK 内容与已保存的 SHA-256 不一致");
        }

        Entry entry = new Entry(sha256,
            modifiedAt,
            attributes.size(),
            HexFormat.of().formatHex(md5.digest()),
            info,
            SpkInspector.readIcon(file) != null,
            identity);
        BasicFileAttributes now = Files.readAttributes(file,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS);
        if (!now.isRegularFile() ||
            attributes.size() != now.size() ||
            !attributes.lastModifiedTime().equals(now.lastModifiedTime()) ||
            (identity != null && !identity.equals(identity(file, now)))) {
            throw new IOException("读取期间 SPK 文件有变化");
        }
        if (!persist || identity == null) return entry;
        Path temporary = Files.createTempFile(index.getParent(),
            "dsm-index-",
            ".tmp");
        try {
            objectMapper.writeValue(temporary.toFile(), entry);
            Files.move(temporary,
                index,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
        return entry;
    }

    // 仅凭 mtime 和大小无法发现同尺寸替换后恢复原时间的文件。
    private String identity(Path file,
        BasicFileAttributes attributes) throws IOException {
        if (attributes.fileKey() == null) return null;
        try {
            Object changed = Files.getAttribute(file,
                "unix:ctime",
                LinkOption.NOFOLLOW_LINKS);
            return changed == null
                ? null
                : attributes.fileKey() + "@" + changed;
        } catch (UnsupportedOperationException
            | IllegalArgumentException unsupported) {
            return null;
        }
    }

    /**
     * 获取运行时提供的摘要算法。
     */
    private MessageDigest digest(String algorithm) throws IOException {
        try {
            return MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException exception) {
            throw new IOException("无法初始化摘要算法 " + algorithm, exception);
        }
    }

    /**
     * 与指定文件版本绑定的 DSM 元数据。
     */
    public record Entry(String sha256,
        String modifiedAt,
        long size,
        String md5,
        Map<String, String> info,
        Boolean iconAvailable,
        String identity) {}
}
