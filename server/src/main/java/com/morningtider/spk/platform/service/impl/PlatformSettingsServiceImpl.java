package com.morningtider.spk.platform.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.support.Ds920Compatibility;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.dto.GitFetchSettings;
import com.morningtider.spk.platform.dto.OperationalWarning;
import com.morningtider.spk.platform.dto.PlatformSettingsDto;
import com.morningtider.spk.platform.dto.PolicyRevision;
import com.morningtider.spk.platform.dto.RuntimePolicy.WarningLimits;
import com.morningtider.spk.platform.mapper.AutomationSettingsMapper;
import com.morningtider.spk.platform.mapper.GitFetchSettingsMapper;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.upstream.service.GitCredentialService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.web.servlet.MultipartProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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

    @Resource
    private AutomationSettingsMapper automationSettings;

    @Resource
    private GitCredentialService gitCredentials;

    @Resource
    private ObjectMapper mapper;

    @Value("${platform.private-package-ids:}")
    private String privateIds;

    @Value("${SPK_BUILD_DEPENDENCY_ARCHIVES:}")
    private String cacheDir;

    @Resource
    private ApplicationEventPublisher events;

    @Override
    public List<OperationalWarning> warnings() {
        WarningLimits thresholds = automation().runtime().warnings();
        long cutoff =
            System.currentTimeMillis() -
            Duration.ofMinutes(thresholds.overdueMinutes()).toMillis();
        List<OperationalWarning> results = new ArrayList<>(automationSettings.warnings(cutoff,
                thresholds.consecutiveFailures()));
        if (!cacheDir.isBlank()) {
            try {
                Path path = Path.of(cacheDir);
                if (!Files.isDirectory(path)) results.add(new OperationalWarning("CACHE_UNAVAILABLE", "依赖归档", 1));
                else if (Files.getFileStore(path).getUsableSpace() <
                    (long) thresholds.cacheFreeGiB() * 1024 * 1024 * 1024) results.add(new OperationalWarning("CACHE_LOW",
                        "依赖归档",
                        thresholds.cacheFreeGiB()));
            } catch (IOException error) {
                results.add(new OperationalWarning("CACHE_UNAVAILABLE", "依赖归档", 1));
            }
        }
        return results;
    }

    @Value("${SPK_TARGET_DSM:}")
    private String deploymentFirmware;

    @Override
    public String acceptanceFirmware() {
        String configured = automation().runtime().acceptanceFirmware();
        if (configured != null) return configured;
        if (deploymentFirmware.startsWith("7.") &&
            Ds920Compatibility.supportedMinimum(deploymentFirmware)) return deploymentFirmware;
        return Ds920Compatibility.ACCEPTANCE_FIRMWARE;
    }

    @Override
    public Set<String> lockedPackages() {
        return Arrays.stream(privateIds.split(","))
            .map(String::strip)
            .filter(id -> !id.isEmpty())
            .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public AutomationSettings automation() {
        return decode(automationSettings.current());
    }

    @Override
    public List<PolicyRevision> revisions() {
        return automationSettings.revisions();
    }

    @Override
    public AutomationSettings history(long revision) {
        String json = automationSettings.history(revision);
        if (json == null) throw new BuildException(BuildErrorCode.BUILD_POLICY_MISSING);
        return decode(json);
    }

    private AutomationSettings decode(String json) {
        try {
            return json == null
                ? AutomationSettings.defaults()
                : mapper.readValue(json, AutomationSettings.class);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("无法读取自动化配置", error);
        }
    }

    @Override
    @Transactional
    public void saveAutomation(AutomationSettings settings, String operator) {
        String credential = settings.services().githubCredentialId();
        if (credential != null) {
            gitCredentials.resolveGithubApi(credential);
        }
        try {
            String snapshot = mapper.writeValueAsString(settings.atRevision(settings.revision() + 1));
            if (automationSettings.append(settings.revision(), snapshot) != 1) {
                throw new BuildException(BuildErrorCode.BUILD_POLICY_CONFLICT);
            }
            automationSettings.author(settings.revision() + 1, operator);
            automationSettings.save(snapshot);
            events.publishEvent(settings.services());
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("无法保存自动化配置", error);
        }
    }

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
        Integer recovery = automation().runtime().recoveryDays();
        return new PlatformSettingsDto(publicBaseUrl,
            Path.of(storageDirectory).toAbsolutePath().toString(),
            multipartProperties.getMaxFileSize().toBytes(),
            multipartProperties.getMaxRequestSize().toBytes(),
            recovery == null ? archiveRecoveryDays : recovery);
    }
}
