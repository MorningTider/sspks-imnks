package com.morningtider.spk.gittransfer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;

import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Bind;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Comparison;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Source;
import com.morningtider.spk.gittransfer.service.GitWorkflowService;
import com.morningtider.spk.portable.dto.TransferDto.Document;
import com.morningtider.spk.portable.dto.TransferDto.Draft;
import com.morningtider.spk.portable.dto.TransferDto.Preview;
import com.morningtider.spk.portable.dto.TransferDto.Request;
import com.morningtider.spk.portable.service.WorkflowTransferService;
import com.morningtider.spk.upstream.service.impl.HttpsGitVersionLookup;
import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * 只替换 Git 传输，以实际的跨格式规范化文档完成导出比较、预览保存和关联。
 */
@SpringBootTest(properties = {
        "platform.admin-password=git-transfer-test",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
    })
class GitPortableFlowTest {

    @TempDir
    static Path storage;

    @Resource
    private JdbcTemplate db;

    @Resource
    private GitWorkflowService service;

    @Resource
    private WorkflowTransferService transfer;

    @MockitoBean
    private HttpsGitVersionLookup git;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + storage.resolve("git.db"));
        properties.add("platform.storage", () ->
            storage.resolve("spks").toString());
        properties.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            storage.resolve("dependencies").toString());
        properties.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            storage.resolve("images").toString());
    }

    @Test
    void exportAndGitImportShareOneCanonicalDigestWithoutApplyingTheDraft() {
        String repository = "https://git.example/team/library";
        db.update("""
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch)
            VALUES('repo','Repository',?,'RELEASE','',''),('stored','Stored','','WORKSPACE','',''),('blank','Blank','','WORKSPACE','','')
            """,
            repository);
        db.update("""
            INSERT INTO upstream_workflows(project_id,scheduled,revision,steps_json)
            VALUES('stored',0,'r1','[{"kind":"GATE","after":[],"name":"确认","id":"a","value":""}]')
            """);
        Document yaml = transfer.export("stored", "YAML");
        Source source = new Source("repo", "a".repeat(40), "pipeline.yaml");
        when(git.workflowFile(eq(repository),
                eq(source.commit()),
                eq(source.path()),
                isNull(),
                anyInt())).thenReturn(("# comment-from-repository\n" + yaml.content()).getBytes(StandardCharsets.UTF_8));
        Comparison compare = service.compare("stored", source);
        assertFalse(compare.content().contains("comment-from-repository"));
        assertEquals(0, compare.changeCount());
        assertEquals(yaml.digest(), compare.digest());
        assertEquals(transfer.export("stored", "JSON").digest(),
            compare.previousDigest());
        assertEquals("r1",
            service
                .link("stored",
                    new Bind(source, compare.digest(), null, "r1"),
                    "admin")
                .projectRevision());
        Comparison incoming = service.compare("blank", source);
        Request request = new Request("blank",
            incoming.format(),
            incoming.content(),
            Map.of(),
            null,
            "");
        Preview preview = transfer.preview(request);
        assertTrue(preview.valid(), preview::toString);
        Draft draft = transfer.save(request, "admin");
        assertEquals(incoming.digest(), draft.digest());
        assertEquals(draft.id(),
            service
                .link("blank",
                    new Bind(source, draft.digest(), draft.id(), null),
                    "admin")
                .draftId());
        assertEquals(0,
            db.queryForObject("SELECT COUNT(*) FROM upstream_workflows WHERE project_id='blank'",
                Integer.class));
    }
}
