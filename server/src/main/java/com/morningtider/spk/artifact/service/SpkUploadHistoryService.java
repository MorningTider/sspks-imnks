package com.morningtider.spk.artifact.service;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkUploadFailure;
import com.morningtider.spk.common.vo.ListPage;
import org.springframework.web.multipart.MultipartFile;

/** 后台上传及失败记录。 */
public interface SpkUploadHistoryService {
    /** 按现有规则上传安装包，失败时记录本次尝试。 */
    SpkArtifactDto upload(MultipartFile file, String actor) throws Exception;

    /** 按文件名、原因、操作账号或错误码分页查询失败记录。 */
    ListPage<SpkUploadFailure> failures(String keyword,
        String errorCode,
        int page,
        int pageSize);
}
