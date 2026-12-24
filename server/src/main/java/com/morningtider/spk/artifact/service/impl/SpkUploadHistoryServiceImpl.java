package com.morningtider.spk.artifact.service.impl;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkUploadFailure;
import com.morningtider.spk.artifact.mapper.SpkUploadFailureMapper;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkUploadHistoryService;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.common.vo.ListPage;
import jakarta.annotation.Resource;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/** 使用既有上传入口保存草稿，并记录安全的失败诊断。 */
@Slf4j
@Service
public class SpkUploadHistoryServiceImpl implements SpkUploadHistoryService {

    @Resource
    private PackageStore packages;

    @Resource
    private SpkUploadFailureMapper records;

    @Override
    public SpkArtifactDto upload(MultipartFile file,
        String actor) throws Exception {
        try {
            return packages.upload(file, actor);
        } catch (Exception failure) {
            String code = "500";
            String reason = "安装包处理失败，请查看平台日志。";
            if (failure instanceof ServiceException known) {
                code = known.getErrorCode();
                reason = known.getMessage();
            }
            try {
                records.insert(new SpkUploadFailure(UUID.randomUUID().toString(),
                        fileName(file.getOriginalFilename()),
                        file.getSize(),
                        code,
                        reason,
                        actor,
                        System.currentTimeMillis()));
            } catch (RuntimeException logFailure) {
                log.warn("无法记录 SPK 上传失败（{}）",
                    logFailure.getClass().getSimpleName());
            }
            throw failure;
        }
    }

    @Override
    @Transactional(readOnly = true)
    public ListPage<SpkUploadFailure> failures(String keyword,
        String errorCode,
        int page,
        int pageSize) {
        return ListPage.read(page,
            pageSize,
            records.count(keyword, errorCode),
            (offset, limit) -> records.page(keyword, errorCode, offset, limit));
    }

    private String fileName(String original) {
        if (original == null || original.isBlank()) return "未命名文件";
        String normalized = original.replace('\\', '/');
        String name = normalized
            .substring(normalized.lastIndexOf('/') + 1)
            .replaceAll("\\p{Cntrl}", " ")
            .strip();
        return name.isEmpty()
            ? "未命名文件"
            : name.substring(0, Math.min(name.length(), 255));
    }
}
