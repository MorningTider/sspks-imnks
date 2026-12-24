package com.morningtider.spk.diff.service.impl;

import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.diff.dto.ArtifactDiffDto;
import com.morningtider.spk.diff.exception.DiffErrorCode;
import com.morningtider.spk.diff.exception.DiffException;
import com.morningtider.spk.diff.service.ArtifactDiffService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import org.springframework.stereotype.Service;

/**
 * 每个实例只允许一个对比任务。比较前核对原包摘要，读取后复核文件身份。
 */
@Service
public class ArtifactDiffServiceImpl implements ArtifactDiffService {

    @Resource
    private PackageStore packages;

    private final Semaphore active = new Semaphore(1);

    @Override
    public ArtifactDiffDto compare(String baseId, String currentId) {
        if (baseId.isBlank() || baseId.equals(currentId)) throw new DiffException(DiffErrorCode.BASE_INVALID);
        if (!active.tryAcquire()) throw new DiffException(DiffErrorCode.ALREADY_RUNNING);
        try {
            SpkDiffIndex base = inspect(packages.verifyFile(baseId));
            SpkDiffIndex current = inspect(packages.verifyFile(currentId));
            return base.compareTo(current);
        } catch (IOException | IllegalArgumentException exception) {
            throw new DiffException(DiffErrorCode.FILE_INVALID, exception);
        } finally {
            active.release();
        }
    }

    private SpkDiffIndex inspect(SpkFileVerification verified) throws IOException {
        SpkDiffIndex index = SpkDiffIndex.read(verified.file(),
            verified.sha256());
        BasicFileAttributes before = verified.attributes();
        BasicFileAttributes after = Files.readAttributes(verified.file(),
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS);
        if (!after.isRegularFile() ||
            !Objects.equals(before.fileKey(), after.fileKey()) ||
            before.size() != after.size() ||
            !before.lastModifiedTime().equals(after.lastModifiedTime())) {
            throw new DiffException(DiffErrorCode.FILE_INVALID);
        }
        return index;
    }
}
