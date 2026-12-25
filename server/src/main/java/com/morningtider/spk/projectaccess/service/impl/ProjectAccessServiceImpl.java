package com.morningtider.spk.projectaccess.service.impl;

import com.morningtider.spk.device.dto.DeviceConnectionChanged;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.service.DeviceService;
import com.morningtider.spk.portable.dto.TransferDto;
import com.morningtider.spk.portable.service.WorkflowTransferService;
import com.morningtider.spk.projectaccess.dto.MemberTerminalRevoked;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Device;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Document;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Draft;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Grant;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Installed;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Member;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Project;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Review;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Submission;
import com.morningtider.spk.projectaccess.dto.ProjectAccessDto.Target;
import com.morningtider.spk.projectaccess.entity.MemberDraftDo;
import com.morningtider.spk.projectaccess.exception.ProjectAccessErrorCode;
import com.morningtider.spk.projectaccess.exception.ProjectAccessException;
import com.morningtider.spk.projectaccess.mapper.MemberAccessMapper;
import com.morningtider.spk.projectaccess.service.ProjectAccessService;
import com.morningtider.spk.projectaccess.vo.ProjectAccessVo.Directory;
import com.morningtider.spk.projectaccess.vo.ProjectAccessVo.Space;
import jakarta.annotation.Resource;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 项目成员不继承设备、子项目、凭据、工作流执行和发布权限。
 * 权限检查与数据读取使用同一数据库快照，撤权后下一请求即时生效。
 */
@Service
@Transactional(readOnly = true)
public class ProjectAccessServiceImpl implements ProjectAccessService {

    @Resource
    private MemberAccessMapper members;

    @Resource
    private DeviceService inventory;

    @Resource
    private WorkflowTransferService transfer;

    @Resource
    private ApplicationEventPublisher events;

    private ProjectAccessException denied() {
        return new ProjectAccessException(ProjectAccessErrorCode.DENIED);
    }

    private ProjectAccessException invalid() {
        return new ProjectAccessException(ProjectAccessErrorCode.INVALID);
    }

    private ProjectAccessException changed() {
        return new ProjectAccessException(ProjectAccessErrorCode.CHANGED);
    }

    private String memberFilter(String actor) {
        String role = members.account(actor);
        if ("ADMIN".equals(role)) return null;
        if (!"USER".equals(role)) throw denied();
        return actor;
    }

    private void requireAdmin(String actor) {
        if (memberFilter(actor) != null) throw denied();
    }

    private Project project(String actor, String id) {
        if (id == null) throw denied();
        return members
            .projects(memberFilter(actor), id)
            .stream()
            .findFirst()
            .orElseThrow(this::denied);
    }

    private void requireRole(Project project, String role) {
        if (!role.equals(project.role()) && !"ADMIN".equals(project.role())) throw denied();
    }

    @Override
    public Directory directory(String actor) {
        requireAdmin(actor);
        List<Target> targets = inventory
            .list()
            .stream()
            .map(d ->
                new Target(d.id(), d.name(), d.environment(), eligible(d)))
            .toList();
        return new Directory(members.accounts(),
            members.projects(null, null),
            targets,
            members.members(),
            members.grants(null));
    }

    @Override
    @Transactional
    public void assign(String actor, Member member) {
        requireAdmin(actor);
        if (!"USER".equals(members.account(member.username()))) throw invalid();
        project(actor, member.projectId());
        if (member.role() == null) {
            members.withdraw(member);
            return;
        }
        if (!Set.of("DEVELOPER", "REVIEWER", "VIEWER").contains(member.role())) throw invalid();
        members.manage(member.projectId());
        members.assign(member);
    }

    private boolean eligible(DeviceDto d) {
        return ("TEST".equals(d.environment()) &&
            Boolean.TRUE.equals(d.enabled()) &&
            d.credentialConfigured() &&
            d.fingerprint() != null &&
            !d.username().isBlank() &&
            !"OFFLINE".equals(d.status()));
    }

    @Override
    @Transactional
    public void grant(String actor, Grant grant, boolean confirmed) {
        requireAdmin(actor);
        if (!"USER".equals(members.account(grant.username()))) throw invalid();
        DeviceDto d = inventory.get(grant.deviceId());
        if (grant.terminal() && (!confirmed || !eligible(d))) throw invalid();
        if (!grant.view() && !grant.terminal()) members.revoke(grant.username(),
            grant.deviceId());
        else members.grant(grant, grant.terminal() ? d.fingerprint() : null);
        if (!grant.terminal()) events.publishEvent(new MemberTerminalRevoked(grant.deviceId(), grant.username()));
    }

    /**
     * 连接配置变化后需要管理员重新确认目标。周期性状态刷新不触发该事件。
     *
     * @param event 设备变更
     */
    @EventListener
    @Transactional
    public void resetDeviceGrants(DeviceConnectionChanged event) {
        members.revoke(null, event.id());
    }

    @Override
    public List<Project> projects(String actor) {
        return members.projects(memberFilter(actor), null);
    }

    @Override
    public Space space(String actor, String id) {
        Project current = project(actor, id);
        return new Space(current, members.runs(id), members.drafts(id, null));
    }

    private Draft draft(String id, String draftId) {
        if (draftId == null) throw denied();
        return members
            .drafts(id, draftId)
            .stream()
            .findFirst()
            .orElseThrow(this::denied);
    }

    @Override
    @Transactional
    public Draft submit(String actor, String id, Submission request) {
        Project current = project(actor, id);
        requireRole(current, "DEVELOPER");
        if (!Objects.equals(current.revision(), request.expectedRevision())) throw changed();
        TransferDto.Document document = transfer.inspect(request.content(),
            request.format());
        if (!current.source().equals(document.source())) throw new ProjectAccessException(ProjectAccessErrorCode.TARGET);
        String draftId = UUID.randomUUID().toString();
        MemberDraftDo row = new MemberDraftDo(draftId,
            id,
            current.revision(),
            document.digest(),
            document.format(),
            document.content(),
            actor,
            System.currentTimeMillis());
        if (members.submit(row) != 1) throw changed();
        return draft(id, draftId);
    }

    @Override
    public Document document(String actor, String id, String draftId) {
        Project current = project(actor, id);
        Draft summary = draft(id, draftId);
        if (!"DEVELOPER".equals(current.role()) ||
            !actor.equals(summary.creator())) requireRole(current, "REVIEWER");
        MemberDraftDo row = members.body(id, draftId);
        TransferDto.Document checked = transfer.inspect(row.content(),
            row.format());
        if (!checked.digest().equals(summary.digest())) throw changed();
        return new Document(summary, checked.format(), checked.content());
    }

    @Override
    @Transactional
    public Draft review(String actor,
        String id,
        String draftId,
        Review request) {
        Project current = project(actor, id);
        requireRole(current, "REVIEWER");
        Draft submission = draft(id, draftId);
        if (actor.equals(submission.creator())) throw denied();
        if (!"PENDING".equals(submission.status()) ||
            !Objects.equals(current.revision(), submission.revision()) ||
            !Objects.equals(request.expectedRevision(),
                submission.revision()) ||
            !submission.digest().equals(request.digest())) throw changed();
        String note = request.note();
        if (request.approved() == null ||
            (note != null &&
                (note.length() > 300 ||
                    note.chars().anyMatch(Character::isISOControl)))) throw new ProjectAccessException(ProjectAccessErrorCode.REVIEW);
        document(actor, id, draftId);
        Draft decision = new Draft(draftId,
            id,
            submission.revision(),
            submission.digest(),
            submission.creator(),
            request.approved() ? "APPROVED" : "REJECTED",
            submission.createdAt(),
            actor,
            System.currentTimeMillis(),
            note);
        if (members.review(decision) != 1) throw changed();
        return decision;
    }

    @Override
    public List<Device> devices(String actor) {
        if (memberFilter(actor) == null) return List.of();
        return members
            .grants(actor)
            .stream()
            .filter(g -> g.view() || g.terminal())
            .map(this::visibleDevice)
            .toList();
    }

    private Device visibleDevice(Grant g) {
        DeviceDto d = inventory.get(g.deviceId());
        // 管理员保留上次快照用于诊断，设备移交或重新授权后成员只能看到该连接最近成功同步的清单。
        DeviceSnapshotDto snapshot =
            g.view() && "ONLINE".equals(d.status()) ? d.snapshot() : null;
        boolean shell = g.terminal() && eligible(d);
        List<Installed> packages =
            snapshot == null
                ? List.of()
                : snapshot
                      .packages()
                      .stream()
                      .map(p ->
                          new Installed(p.packageId(),
                              p.name(),
                              p.version(),
                              p.status()))
                      .toList();
        return new Device(d.id(),
            d.name(),
            d.environment(),
            g.view(),
            shell,
            d.status(),
            snapshot != null ? d.lastSyncAt() : null,
            shell ? d.host() : null,
            shell ? d.fallbackHost() : null,
            shell ? d.username() : null,
            shell ? d.port() : null,
            shell ? d.fingerprint() : null,
            snapshot == null ? null : snapshot.model(),
            snapshot == null ? null : snapshot.architecture(),
            snapshot == null ? null : snapshot.dsmVersion(),
            packages);
    }
}
