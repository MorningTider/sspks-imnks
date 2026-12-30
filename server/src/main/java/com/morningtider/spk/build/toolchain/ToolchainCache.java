package com.morningtider.spk.build.toolchain;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.entity.ToolchainCacheDo;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.ToolchainCacheMapper;
import com.morningtider.spk.build.toolchain.ToolchainCatalog.Query;
import com.morningtider.spk.build.toolchain.ToolchainCatalog.Resolution;
import com.morningtider.spk.build.toolchain.TrustedToolImages.Access;
import com.morningtider.spk.platform.dto.OperationsPolicy;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 按当前授权来源、出口、架构及声明缓存完整匹配结果。原始索引和项目证据不入库。
 * 断网复用不延长有效期。证书、授权、内容和摘要错误禁止走离线分支。
 */
@Slf4j
@Component
public class ToolchainCache {

    private final Set<ToolchainCacheDo> revoked = ConcurrentHashMap.newKeySet();

    @Resource
    private ToolchainCacheMapper records;

    @Resource
    private ObjectMapper json;

    @Resource
    private TrustedToolImages images;

    @Resource
    private PlatformSettingsService settings;

    /** 一次工具匹配的验证来源及有效时间，Unix 毫秒。 */
    public record Verification(String state,
        long verifiedAt,
        long expiresAt,
        long offlineUntil,
        String route,
        String origin,
        String warning) {}

    record Entry(Query query, Verification verification) {}

    OperationsPolicy policy() {
        return settings.operations();
    }

    static String scope(Access access) {
        String value =
            access.origin() + "\n" + access.route() + "\n" + access.proxy();
        if (!access.fallbacks().isEmpty()) value +=
            "\nmirror-fallback:" + access.fallbacks();
        if (!access.metadata().isEmpty()) value +=
            "\nmetadata:" + access.metadata();
        if (access.revision() != 0) value += "\nmanaged:" + access.revision();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private String requirements(Query query) {
        List<ToolRequirement> rules = query
            .tools()
            .stream()
            .map(rule ->
                new ToolRequirement(rule.tool(), rule.constraint(), ""))
            .toList();
        try {
            return json.writeValueAsString(new Query(query.template(), query.platform(), rules));
        } catch (JsonProcessingException failure) {
            throw new BuildException(BuildErrorCode.TOOLCHAIN_CACHE_INVALID,
                failure);
        }
    }

    private Verification describe(OperationsPolicy policy,
        long at,
        Access access,
        String warning,
        boolean live) {
        long now = System.currentTimeMillis();
        long expires =
            at + TimeUnit.MINUTES.toMillis(policy.toolchainCacheMinutes());
        long until = Math.max(expires,
            at + TimeUnit.HOURS.toMillis(policy.toolchainOfflineHours()));
        String state = live
            ? "LIVE"
            : now < expires
              ? "FRESH"
              : now < until
                ? "STALE"
                : "EXPIRED";
        return new Verification(state,
            at,
            expires,
            until,
            access.route(),
            access.origin(),
            warning);
    }

    private static boolean valid(Query query,
        String image,
        String lock,
        List<ToolRequirement> rules) {
        return (lock != null &&
            lock.startsWith(query.platform() + ";") &&
            ToolchainCatalog.validLock(query.template(), image, lock) &&
            ToolchainCatalog.matches(query.template(),
                rules,
                ToolchainCatalog.versions(lock)));
    }

    private static Resolution result(Query query,
        ToolchainCacheDo record,
        Verification verification) {
        return new Resolution(query.template(),
            query.platform(),
            record.image(),
            record.toolchainLock(),
            record.tag(),
            ToolchainCatalog.versions(record.toolchainLock()),
            "REGISTRY",
            null,
            verification);
    }

    private void confirm(Query query, Access initial) {
        if (!policy().toolchainPublicEnabled()) throw new BuildException(BuildErrorCode.TOOLCHAIN_UNAVAILABLE);
        if (!initial.equals(images.access(query.template()))) {
            throw new BuildException(BuildErrorCode.TOOLCHAIN_ROUTE_CHANGED);
        }
    }

    /**
     * 失效不随流水线提交一起回滚。先禁止本进程复用，再等外层事务释放 SQLite 写锁。
     * 回调执行时原连接仍归事务管理器持有，不能同步等待第二条连接。
     */
    private void revoke(ToolchainCacheDo row) {
        if (!revoked.add(row)) return;
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            deleteRevoked(row);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    Thread.startVirtualThread(() -> deleteRevoked(row));
                }
            });
    }

    private void deleteRevoked(ToolchainCacheDo row) {
        try {
            records.invalidate(row);
            revoked.remove(row);
        } catch (DataAccessException failure) {
            log.warn("工具目录失效记录暂未清除，继续禁止复用，下次同步重试");
        }
    }

    void retryRevocations() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            revoked.forEach(this::deleteRevoked);
        }
    }

    Verification preview(Query query,
        List<ToolRequirement> rules,
        Access access) {
        ToolchainCacheDo row = records.find(scope(access), requirements(query));
        if (row == null ||
            revoked.contains(row) ||
            row.verifiedAt() > System.currentTimeMillis() ||
            !valid(query, row.image(), row.toolchainLock(), rules)) return null;
        return describe(policy(), row.verifiedAt(), access, null, false);
    }

    Resolution resolve(Query query,
        List<ToolRequirement> rules,
        boolean refresh,
        Supplier<Resolution> online) {
        Access access = images.access(query.template());
        String scope = scope(access);
        String requirements = requirements(query);
        ToolchainCacheDo row = records.find(scope, requirements);
        if (row != null && revoked.contains(row)) row = null;
        if (row != null &&
            (row.verifiedAt() > System.currentTimeMillis() ||
                !valid(query, row.image(), row.toolchainLock(), rules))) {
            revoke(row);
            row = null;
        }
        if (row != null && !refresh) {
            Verification hit = describe(policy(),
                row.verifiedAt(),
                access,
                null,
                false);
            if ("FRESH".equals(hit.state())) {
                confirm(query, access);
                return result(query, row, hit);
            }
        }
        Resolution live;
        try {
            live = images.withAccess(access, online);
            if (!valid(query, live.image(), live.lock(), rules)) throw new BuildException(BuildErrorCode.TOOLCHAIN_DATA);
        } catch (BuildException failure) {
            if (row == null) throw failure;
            if (!TrustedToolImages.transientFailure(failure)) {
                revoke(row);
                throw failure;
            }
            Verification stale = describe(policy(),
                row.verifiedAt(),
                access,
                failure.getMessage(),
                false);
            if (refresh ||
                !"STALE".equals(stale.state()) ||
                revoked.contains(row) ||
                !row.equals(records.find(scope, requirements))) throw failure;
            confirm(query, access);
            return result(query, row, stale);
        }
        confirm(query, access);
        ToolchainCacheDo verified = new ToolchainCacheDo(scope,
            requirements,
            live.image(),
            live.lock(),
            live.tag(),
            System.currentTimeMillis());
        records.save(verified);
        records.trim();
        return result(query,
            verified,
            describe(policy(), verified.verifiedAt(), access, null, true));
    }

    /** 仅本次仍有权限访问的来源可参与后台刷新。 */
    List<Entry> entries(List<String> templates, OperationsPolicy policy) {
        Map<String, Access> known = new HashMap<>();
        List<Entry> entries = new ArrayList<>();
        for (ToolchainCacheDo row : records.all()) {
            if (revoked.contains(row)) continue;
            try {
                Query query = json.readValue(row.requirements(), Query.class);
                if (!templates.contains(query.template())) continue;
                Access access = known.computeIfAbsent(query.template(),
                    images::access);
                if (row.scope().equals(scope(access))) {
                    entries.add(new Entry(query,
                            describe(policy,
                                row.verifiedAt(),
                                access,
                                null,
                                false)));
                }
            } catch (JsonProcessingException malformed) {
                // 状态查询不修复数据，损坏的行不参与同步。
                continue;
            } catch (BuildException denied) {
                // 部署撤回授权后排除对应缓存，仍允许查看目录并切回官方源。
                if (!BuildErrorCode.NETWORK_ROUTE_INVALID.getCode().equals(denied.getErrorCode()) &&
                    !BuildErrorCode.TOOLCHAIN_PROXY.getCode().equals(denied.getErrorCode()) &&
                    !BuildErrorCode.TOOLCHAIN_PUBLIC_DIRECT.getCode().equals(denied.getErrorCode()) &&
                    !BuildErrorCode.TOOLCHAIN_ENTRY_CONFLICT.getCode().equals(denied.getErrorCode())) throw denied;
            }
        }
        return entries;
    }

    String route() {
        return images.routeName();
    }
}
