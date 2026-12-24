package com.morningtider.spk.diff.service.impl;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.service.PackageStore;
import jakarta.annotation.Resource;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 校验对比接口权限、产物绑定及摘要复核。所有制品和数据库均为测试临时文件。
 */
@SpringBootTest(properties = {
        "SPK_DEFAULT_WORKFLOW_ONLY=false",
        "platform.admin-password=compare-local-test",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
    })
@AutoConfigureMockMvc
@TestExecutionListeners(DependencyInjectionTestExecutionListener.class)
class ArtifactDiffApiTest {

    @TempDir
    static Path storage;

    @Resource
    private MockMvc mvc;

    @Resource
    private PackageStore packages;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("platform.storage", () ->
            storage.resolve("spks").toString());
        properties.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            storage.resolve("dependencies").toString());
        properties.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            storage.resolve("images").toString());
    }

    @Test
    void restrictsComparisonToVerifiedFilesAndAdministrators() throws Exception {
        SpkArtifactDto before = upload(false);
        SpkArtifactDto after = upload(true);
        String path =
            "/api/admin/packages/" +
            after.getId() +
            "/diff?base=" +
            before.getId();
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).with(user("reader"))).andExpect(status().isForbidden());
        mvc.perform(get(path).with(user("tester").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.baseSha256").value(before.getSha256()))
            .andExpect(jsonPath("$.data.currentSha256").value(after.getSha256()))
            .andExpect(jsonPath("$.data.addedDependencies[0]").value("Next"));
        Files.writeString(packages.verificationFile(before.getId()),
            "replaced");
        mvc.perform(get(path).with(user("tester").roles("ADMIN"))).andExpect(status().isConflict());
    }

    private SpkArtifactDto upload(boolean update) throws Exception {
        Path file = DiffFixture.file(storage, "Example", update, "bin/worker");
        return packages.upload(new MockMultipartFile("file",
                "example.spk",
                "application/octet-stream",
                Files.readAllBytes(file)));
    }
}
