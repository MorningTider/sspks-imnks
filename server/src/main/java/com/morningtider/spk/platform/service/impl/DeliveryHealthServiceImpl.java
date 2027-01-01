package com.morningtider.spk.platform.service.impl;

import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.platform.dto.DeliveryHealth;
import com.morningtider.spk.platform.dto.DeliveryHealth.Pool;
import com.morningtider.spk.platform.dto.DeliveryHealth.Version;
import com.morningtider.spk.platform.entity.DeliveryVersionDo;
import com.morningtider.spk.platform.mapper.DeliveryHealthMapper;
import com.morningtider.spk.platform.service.DeliveryHealthService;
import com.morningtider.spk.platform.service.PlatformEventService;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.system.ApplicationHome;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 进程启动时冻结发行信息，切换目录后不能把旧进程误报为新版。 */
@Service
public class DeliveryHealthServiceImpl implements DeliveryHealthService {

    @Resource
    private DeliveryHealthMapper mapper;

    @Resource
    private PlatformEventService events;

    private final Map<String, Release> revisions = new ConcurrentHashMap<>();
    private final Release release = release();

    private record Release(String revision, String digest) {}

    private Release release() {
        try {
            ApplicationHome home = new ApplicationHome(DeliveryHealthServiceImpl.class);
            if (home.getSource() == null || !home.getSource().isFile()) return new Release(null, null);
            Path jar = home.getSource().toPath();
            Path file = jar.resolveSibling("revision");
            String value =
                Files.isRegularFile(file) &&
                !Files.isSymbolicLink(file) &&
                Files.size(file) <= 65
                    ? Files.readString(file).strip()
                    : "";
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream stream = new DigestInputStream(Files.newInputStream(jar),
                    digest)) {
                stream.transferTo(OutputStream.nullOutputStream());
            }
            return new Release(value.matches("[a-f0-9]{40}") ? value : null,
                HexFormat.of().formatHex(digest.digest()));
        } catch (IOException
            | NoSuchAlgorithmException
            | SecurityException unavailable) {
            return new Release(null, null);
        }
    }

    @Override
    public void observed(String pool, String revision, String manifest) {
        revisions.put(pool,
            new Release(revision != null && revision.matches("[a-f0-9]{40}")
                    ? revision
                    : null,
                manifest != null && manifest.matches("[a-f0-9]{64}")
                    ? manifest
                    : null));
    }

    private Pool versioned(Pool pool) {
        Release version = revisions.getOrDefault(pool.name(),
            new Release(null, null));
        return new Pool(pool.name(),
            pool.lastSeen(),
            pool.mode(),
            version.revision(),
            version.digest());
    }

    @Override
    @Transactional(readOnly = true)
    public DeliveryHealth read() {
        long now = System.currentTimeMillis();
        long since = now - Duration.ofDays(7).toMillis();
        long cutoff = now - Duration.ofMinutes(10).toMillis();
        return new DeliveryHealth(since,
            now,
            release.revision(),
            release.digest(),
            mapper.projects(since, cutoff),
            mapper.pools().stream().map(this::versioned).toList(),
            mapper.holds(),
            mapper.incidents(since, cutoff),
            mapper.alerts(since, cutoff),
            versions());
    }

    private List<Version> versions() {
        List<DeliveryVersionDo> rows = mapper.versions();
        if (rows.isEmpty()) return List.of();
        Map<String, String> published = new HashMap<>();
        for (DeliveryVersionDo.Publication item : mapper.publications()) {
            published.merge(item.project(), item.version(), (left, right) ->
                SpkVersion.newestFirst(left, right) <= 0 ? left : right);
        }
        return rows
            .stream()
            .map(row -> version(row, published.get(row.project())))
            .toList();
    }

    private Version version(DeliveryVersionDo row, String published) {
        String status = row.status();
        String reason = row.reason();
        if (row.held()) {
            status = "REVIEW";
            reason = "上游变更待复核，已暂停新任务和发布。";
        } else if (status == null) {
            status = "UNKNOWN";
            reason = "暂无上游版本检查记录。";
        } else if (row.runState() != null) {
            status = switch (row.runState()) {
                case "FAILED" -> "FAILED";
                case "SUCCEEDED" -> "REISSUED";
                default -> "VERIFYING";
            };
            reason = switch (row.runState()) {
                case "FAILED" -> "同名版本的重发验证失败，请检查流水线运行记录。";
                case "SUCCEEDED" -> "同名版本的重发流水线已完成。";
                case "QUEUED" -> "同名版本的重发任务已排队。";
                case "WAITING" -> "同名版本的重发任务正在等待后续步骤。";
                default -> "正在验证同名版本的新内容。";
            };
        }
        return new Version(row.project(),
            row.name(),
            row.currentRef(),
            row.highestRef(),
            published,
            status,
            reason,
            row.checkedAt());
    }

    @Override
    @Transactional
    public void resolve(String project, String token) {
        if (mapper.resolve(project, token) != 1) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
        events.record("UPSTREAM", project, "CANDIDATE_REVIEWED", null);
    }
}
