package com.morningtider.spk.upstream.component;

import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 清理由单次运行独占的暂存 SPK 和未完成下载。 */
@Component
public class WorkflowStagedFiles {

    @Value("${platform.storage}")
    private String storage;

    /**
     * 移除指定运行的暂存文件。共享依赖归档由归档存储管理。
     *
     * @param runIds 已结束的运行标识
     */
    public void delete(Collection<String> runIds) {
        if (runIds.isEmpty()) return;
        Set<String> ids = Set.copyOf(runIds);
        Path staging = Path.of(storage).resolve("workflow-staging");
        if (!Files.exists(staging)) return;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(staging,
                entry -> ownedBy(entry.getFileName().toString(), ids))) {
            for (Path file : files) Files.deleteIfExists(file);
        } catch (IOException failure) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_STAGING_DELETE_FAILED,
                failure);
        }
    }

    private boolean ownedBy(String name, Set<String> ids) {
        if (name.length() <= 36 || !ids.contains(name.substring(0, 36))) return false;
        String suffix = name.substring(36);
        return (".spk".equals(suffix) ||
            (suffix.startsWith("-") && suffix.endsWith(".spk")) ||
            suffix.matches("[0-9]+[.]part"));
    }
}
