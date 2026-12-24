package com.morningtider.spk.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.morningtider.spk.artifact.support.SpkArchitecture;
import com.morningtider.spk.build.dto.BuildCapacity;
import com.morningtider.spk.build.entity.BuildTaskDo;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildTaskMapper;
import com.morningtider.spk.build.service.BuildImageService;
import jakarta.annotation.Resource;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.transaction.annotation.Transactional;

/** 验证旧队列兼容、架构选择和镜像准备任务的隔离。 */
@SpringBootTest(properties = {
        "platform.admin-password=architecture-test",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "SPK_BUILD_IMAGE_REGISTRIES=registry.example",
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
    })
@TestExecutionListeners({
    DependencyInjectionTestExecutionListener.class,
    TransactionalTestExecutionListener.class,
})
@Transactional
class BuildArchitectureTest {

    @TempDir
    static Path storage;

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private BuildTaskMapper tasks;

    @Resource
    private BuildImageService images;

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
    void targetMustBeUnambiguous() {
        assertEquals("linux/arm64",
            SpkArchitecture.buildPlatform("rtd1296 rtd1619b"));
        assertEquals("linux/amd64",
            SpkArchitecture.buildPlatform("geminilake"));
        assertEquals("linux/amd64", SpkArchitecture.buildPlatform("noarch"));
        assertNull(SpkArchitecture.buildPlatform("armv8 x86_64"));
        assertNull(SpkArchitecture.buildPlatform("unknown"));
        assertThrows(BuildException.class, () ->
            BuildCapacity.checkedTarget("x86_64", "linux/arm64"));
        assertThrows(BuildException.class, () ->
            BuildCapacity.checkedTarget(null, "linux/arm64"));
        assertEquals("linux/arm64",
            BuildCapacity.checkedTarget("arm64", "linux/arm64"));
    }

    @Test
    void claimLeavesOtherArchitecturesInQueue() {
        for (String id : new String[] { "old", "arm" }) {
            jdbc.update("""
                INSERT INTO spk_build_tasks
                (id, project_id, repository, source, ref_name, commit_sha, image, state, queued_at)
                VALUES (?, 'project', 'example.com', 'TAG', 'v1', ?, 'image', 'QUEUED', '2025-01-01T00:00:00Z')
                """,
                id,
                "0".repeat(40));
        }
        jdbc.update("INSERT INTO spk_build_targets VALUES ('arm', 'linux/arm64')");
        assertEquals("old",
            next(BuildCapacity.LEGACY.targetPlatform()).getId());
        assertEquals("arm", next("linux/arm64").getId());
        tasks.deleteById("arm");
        assertNull(next("linux/arm64"));
    }

    private BuildTaskDo next(String target) {
        return tasks.selectClaimable(true,
            true,
            16,
            true,
            true,
            true,
            true,
            true,
            true,
            target);
    }

    @Test
    void pendingImageCannotBeRetargeted() {
        String ref = "registry.example/worker@sha256:" + "a".repeat(64);
        String id = images.enqueue(ref, "linux/arm64").id();
        assertEquals("linux/arm64",
            images.recent().getFirst().targetPlatform());
        assertThrows(BuildException.class, () ->
            images.enqueue(ref, "linux/amd64"));
        assertNull(images.claim(true, "x86-worker", "linux/amd64"));
        assertEquals(id, images.claim(true, "arm-worker", "linux/arm64").id());
    }
}
