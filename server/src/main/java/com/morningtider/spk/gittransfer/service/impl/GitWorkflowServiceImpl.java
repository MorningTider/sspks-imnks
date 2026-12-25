package com.morningtider.spk.gittransfer.service.impl;

import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Bind;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Change;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Comparison;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Link;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Source;
import com.morningtider.spk.gittransfer.entity.GitWorkflowLinkDo;
import com.morningtider.spk.gittransfer.mapper.GitWorkflowMapper;
import com.morningtider.spk.gittransfer.service.GitWorkflowService;
import com.morningtider.spk.portable.component.WorkflowDifference;
import com.morningtider.spk.portable.component.WorkflowDifference.Summary;
import com.morningtider.spk.portable.dto.TransferDto.Document;
import com.morningtider.spk.portable.service.WorkflowTransferService;
import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowMapper;
import com.morningtider.spk.upstream.service.GitCredentialService;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.impl.HttpsGitVersionLookup;
import jakarta.annotation.Resource;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 只通过已保存项目的 HTTPS Git 地址和对应主机凭证读取文档。
 * 联网操作在事务外完成，提交关联时再次核实项目和修订归属。
 */
@Service
public class GitWorkflowServiceImpl implements GitWorkflowService {

    private static final int MAX_BYTES = 256 * 1024;
    private static final Pattern PATH = Pattern.compile("(?:[A-Za-z0-9_.-]+/)*[A-Za-z0-9_.-]+[.](?:json|ya?ml)");

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private UpstreamWorkflowMapper workflows;

    @Resource
    private WorkflowTransferService transfer;

    @Resource
    private GitWorkflowMapper links;

    @Resource
    private GitCredentialService credentials;

    @Resource
    private HttpsGitVersionLookup git;

    @Resource
    private TransactionTemplate transaction;

    private record Checked(UpstreamProjectDto source, Document document) {}

    @Override
    public Comparison compare(String projectId, Source source) {
        Checked checked = read(projectId, source);
        Document incoming = checked.document();
        String revision = revision(projectId);
        Document previous =
            revision == null ? null : transfer.export(projectId, "JSON");
        Summary summary = WorkflowDifference.summarize(previous == null
                ? null
                : transfer.normalized(previous.content(), previous.format()),
            transfer.normalized(incoming.content(), incoming.format()));
        if (!Objects.equals(revision, revision(projectId))) throw mismatch();
        verifyProject(checked);
        return new Comparison(projectId,
            checked.source().id(),
            source.commit(),
            source.path(),
            incoming.format(),
            incoming.content(),
            incoming.digest(),
            previous == null ? null : previous.digest(),
            revision,
            summary.count(),
            summary.count() > summary.changes().size(),
            summary
                .changes()
                .stream()
                .map(item -> new Change(item.path(), item.kind()))
                .toList());
    }

    @Override
    public Link link(String projectId, Bind request, String actor) {
        boolean draft = request.draftId() != null;
        String target = draft ? request.draftId() : request.expectedRevision();
        if (draft == (request.expectedRevision() != null) ||
            target == null ||
            !target.matches("[A-Za-z0-9_-]{1,128}") ||
            request.digest() == null ||
            !request.digest().matches("[0-9a-f]{64}")) throw mismatch();
        Source source = request.source();
        Checked checked = read(projectId, source);
        if (!checked.document().digest().equals(request.digest())) throw mismatch();
        return transaction.execute(status -> {
            verifyProject(checked);
            if (draft) {
                if (!links.matchesDraft(projectId, target, request.digest())) throw mismatch();
            } else if (!target.equals(revision(projectId)) ||
                !request
                    .digest()
                    .equals(transfer.export(projectId, "JSON").digest())) {
                throw mismatch();
            }
            GitWorkflowLinkDo row = new GitWorkflowLinkDo(projectId,
                checked.source().id(),
                checked.source().repository(),
                source.commit(),
                source.path(),
                request.digest(),
                draft ? "DRAFT" : "REVISION",
                target,
                actor,
                System.currentTimeMillis());
            links.save(row);
            return view(links.find(row));
        });
    }

    @Override
    public List<Link> links(String projectId) {
        projects.read(projectId);
        return links.list(projectId).stream().map(this::view).toList();
    }

    private Checked read(String projectId, Source source) {
        validate(source);
        UpstreamProjectDto target = projects.read(projectId);
        UpstreamProjectDto stored =
            source.sourceProjectId() == null ||
            projectId.equals(source.sourceProjectId())
                ? target
                : projects.read(source.sourceProjectId());
        String repository = stored.repository();
        if (UpstreamCandidateDto.WORKSPACE.equals(stored.source()) ||
            repository == null ||
            repository.isBlank()) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_GIT_SOURCE);
        git.validate(repository, "BRANCH", "workflow-file");
        GitRepositoryAccessDto access =
            stored.credentialId() == null
                ? null
                : credentials.resolve(stored.credentialId(), repository);
        try {
            byte[] bytes = git.workflowFile(repository,
                source.commit(),
                source.path(),
                access,
                MAX_BYTES);
            if (bytes.length > MAX_BYTES || bytes.length == 0) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_GIT_FILE);
            String content = StandardCharsets.UTF_8.newDecoder()
                .decode(ByteBuffer.wrap(bytes))
                .toString();
            String format = source.path().endsWith(".json") ? "JSON" : "YAML";
            return new Checked(stored, transfer.inspect(content, format));
        } catch (CharacterCodingException invalid) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_GIT_FILE,
                invalid);
        } catch (UpstreamException invalid) {
            if (UpstreamErrorCode.WORKFLOW_SOURCE_FILE.getCode().equals(invalid.getErrorCode())) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_GIT_FILE,
                    invalid);
            }
            throw invalid;
        }
    }

    private void validate(Source source) {
        if (source == null ||
            source.commit() == null ||
            !source.commit().matches("[a-f0-9]{40}") ||
            UpstreamCandidateDto.EMPTY_WORKSPACE.equals(source.commit()) ||
            source.path() == null ||
            source.path().length() > 240 ||
            !PATH.matcher(source.path()).matches()) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_GIT_INPUT);
        }
        for (String part : source.path().split("/")) {
            if (".".equals(part) ||
                "..".equals(part) ||
                ".git".equalsIgnoreCase(part)) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_GIT_INPUT);
            }
        }
    }

    private void verifyProject(Checked checked) {
        if (!checked.source().equals(projects.read(checked.source().id()))) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
        }
    }

    private String revision(String projectId) {
        UpstreamWorkflowDo current = workflows.selectById(projectId);
        return current == null ? null : current.getRevision();
    }

    private Link view(GitWorkflowLinkDo row) {
        boolean draft = "DRAFT".equals(row.targetKind());
        return new Link(row.projectId(),
            row.sourceProjectId(),
            row.commitSha(),
            row.filePath(),
            row.digest(),
            draft ? row.targetId() : null,
            draft ? null : row.targetId(),
            row.actor(),
            row.linkedAt());
    }

    private UpstreamException mismatch() {
        return new UpstreamException(UpstreamErrorCode.WORKFLOW_GIT_MISMATCH);
    }
}
