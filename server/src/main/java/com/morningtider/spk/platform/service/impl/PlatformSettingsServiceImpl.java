package com.morningtider.spk.platform.service.impl;

import com.morningtider.spk.platform.dto.GitFetchSettings;
import com.morningtider.spk.platform.dto.PlatformSettingsDto;
import com.morningtider.spk.platform.mapper.GitFetchSettingsMapper;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.Resource;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.web.servlet.MultipartProperties;
import org.springframework.stereotype.Service;

/**
 * 读取部署参数和 Spring MVC 实际使用的上传限制。
 */
@Service
public class PlatformSettingsServiceImpl implements PlatformSettingsService {

    @Value("${platform.repository-base-url}")
    private String publicBaseUrl;

    @Value("${platform.storage}")
    private String storageDirectory;

    @Value("${platform.archive-recovery-days}")
    private int archiveRecoveryDays;

    @Resource
    private MultipartProperties multipartProperties;

    @Resource
    private GitFetchSettingsMapper gitFetchSettingsMapper;

    @Override
    public GitFetchSettings gitFetch() {
        return gitFetchSettingsMapper.current();
    }

    @Override
    public void saveGitFetch(GitFetchSettings settings) {
        gitFetchSettingsMapper.update(settings);
    }

    @Override
    public PlatformSettingsDto settings() {
        return new PlatformSettingsDto(publicBaseUrl,
            Path.of(storageDirectory).toAbsolutePath().toString(),
            multipartProperties.getMaxFileSize().toBytes(),
            multipartProperties.getMaxRequestSize().toBytes(),
            archiveRecoveryDays);
    }
}
