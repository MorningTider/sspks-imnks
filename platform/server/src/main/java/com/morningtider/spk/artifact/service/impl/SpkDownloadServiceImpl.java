package com.morningtider.spk.artifact.service.impl;

import com.morningtider.spk.artifact.entity.SpkDownloadDo;
import com.morningtider.spk.artifact.mapper.SpkDownloadMapper;
import com.morningtider.spk.artifact.service.SpkDownloadService;
import jakarta.annotation.Resource;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 将下载事件保存到平台数据库。
 */
@Service
public class SpkDownloadServiceImpl implements SpkDownloadService {

    @Resource
    private SpkDownloadMapper spkDownloadMapper;

    @Override
    public void recordDownload(String artifactId) {
        SpkDownloadDo event = new SpkDownloadDo();
        event.setId(UUID.randomUUID().toString());
        event.setArtifactId(artifactId);
        event.setRequestedAt(Instant.now().toEpochMilli());
        spkDownloadMapper.insert(event);
    }

    @Override
    public long countDownloads(String artifactId) {
        return spkDownloadMapper.countDownloads(artifactId);
    }
}
