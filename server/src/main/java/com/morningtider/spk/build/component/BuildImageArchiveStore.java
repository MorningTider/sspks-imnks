package com.morningtider.spk.build.component;

import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 接收管理员导出的 Docker 归档，并原子地交给构建节点读取。
 */
@Component
public class BuildImageArchiveStore {

    private static final long DISK_RESERVE = 2L * 1024 * 1024 * 1024;
    private static final Pattern IMAGE_ID = Pattern.compile("sha256:[0-9a-f]{64}");

    @Value("${SPK_BUILD_IMAGE_ARCHIVES:}")
    private String directory;

    @Resource
    private PlatformSettingsService settings;

    /**
     * 判断是否配置离线归档目录。
     *
     * @return 是否已配置
     */
    public boolean enabled() {
        return !directory.isBlank();
    }

    /**
     * 读取当前生效的镜像文件大小限制。
     *
     * @return 上限字节数
     */
    public long maxBytes() {
        return settings.operations().imageArchiveBytes();
    }

    /**
     * 判断引用是否是完整的本地镜像 ID。
     *
     * @param image 镜像引用
     * @return 是否是完整本地镜像 ID
     */
    public boolean isImageId(String image) {
        return image != null && IMAGE_ID.matcher(image).matches();
    }

    /**
     * 检查已上传的离线归档是否仍然存在。
     *
     * @param image 完整镜像 ID
     * @return 归档是否可供 Worker 读取
     */
    public boolean contains(String image) {
        return (enabled() &&
            isImageId(image) &&
            Files.isRegularFile(archive(Path.of(directory), image),
                LinkOption.NOFOLLOW_LINKS));
    }

    /**
     * 将完整上传写入共用目录。完整镜像及镜像层由执行端核对。
     *
     * @param content 上传流
     * @param size 文件字节数
     * @param image 预期镜像 ID
     */
    public synchronized void store(InputStream content,
        long size,
        String image) {
        if (!isImageId(image) || size < 1024 || size % 512 != 0) {
            throw new BuildException(BuildErrorCode.BUILD_IMAGE_ARCHIVE_INVALID);
        }
        if (size > maxBytes()) {
            throw new BuildException(BuildErrorCode.BUILD_IMAGE_ARCHIVE_TOO_LARGE);
        }
        Path root = Path.of(directory);
        if (!enabled() ||
            !root.isAbsolute() ||
            !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            throw new BuildException(BuildErrorCode.BUILD_IMAGE_ARCHIVE_STORAGE);
        }
        try {
            if (Files.getFileStore(root).getUsableSpace() - DISK_RESERVE < size) {
                throw new BuildException(BuildErrorCode.BUILD_IMAGE_ARCHIVE_SPACE);
            }
            Path temporary = Files.createTempFile(root, ".image-", ".tmp");
            try {
                try (OutputStream output = Files.newOutputStream(temporary)) {
                    byte[] buffer = new byte[64 * 1024];
                    long remaining = size;
                    while (remaining > 0) {
                        int count = content.read(buffer,
                            0,
                            (int) Math.min(buffer.length, remaining));
                        if (count < 0) {
                            throw new BuildException(BuildErrorCode.BUILD_IMAGE_ARCHIVE_INVALID);
                        }
                        output.write(buffer, 0, count);
                        remaining -= count;
                    }
                    if (content.read() != -1) {
                        throw new BuildException(BuildErrorCode.BUILD_IMAGE_ARCHIVE_INVALID);
                    }
                }
                Files.setPosixFilePermissions(temporary,
                    PosixFilePermissions.fromString("rw-r-----"));
                Files.move(temporary,
                    archive(root, image),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException error) {
            throw new BuildException(BuildErrorCode.BUILD_IMAGE_ARCHIVE_STORAGE,
                error);
        }
    }

    private Path archive(Path root, String image) {
        return root.resolve(image.substring("sha256:".length()) + ".tar");
    }
}
