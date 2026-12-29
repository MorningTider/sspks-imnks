package com.morningtider.spk.source.component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.source.component.ExternalCatalogClient.Route;
import com.morningtider.spk.source.component.SynologyCatalog.File;
import com.morningtider.spk.source.component.SynologyCatalog.Profile;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.net.Proxy;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 按需核实 DSM 公开运行依赖。目录只取公开机型和系统系列，逐个核实需要的下载，
 * 不向群晖发送设备或项目信息。事务内仅复用同一目标的短期证据。
 */
@Component
public class SynologyDownloadCenter {

    private static final long TTL = Duration.ofMinutes(5).toNanos();

    private record Key(Profile profile, Proxy proxy) {}

    private final Map<Key, Snapshot> snapshots = new LinkedHashMap<>();

    @Resource
    private ExternalCatalogClient client;

    @Resource
    private ObjectMapper json;

    @Resource
    private PlatformSettingsService settings;

    /** 仅向解算器提供已核实的版本或阻断原因。 */
    public record Match(String version, String problem) {}

    /** 一次依赖分析共用目标目录和下载探测预算。 */
    public interface Lookup {
        /** 按套件 ID 查询，仅对仍缺失的必需项调用。 */
        Match find(String id);
    }

    private record Snapshot(long started,
        Map<String, File> files,
        Set<String> checked) {
        boolean fresh() {
            return System.nanoTime() - started < TTL;
        }
    }

    /**
     * 创建延迟查询，未使用的目标不会访问网络。
     *
     * @param target 完整的公开机型与架构
     * @param firmware 目标 DSM 版本及构建号
     * @param refresh 是否允许在事务外刷新目录和检测下载
     * @return 本次分析专用的按 ID 查询
     */
    public Lookup lookup(DsmTarget target, String firmware, boolean refresh) {
        if (!settings.operations().synologyDependenciesEnabled()) return id ->
            new Match(null, "群晖官方依赖查询已关闭");
        Profile profile = Profile.from(target, firmware);
        if (profile == null) return id ->
            new Match(null, "请指定完整的群晖机型及 DSM 版本后重试");
        return new Session(profile, refresh);
    }

    private Snapshot snapshot(Key key, SynologyProbe probe) throws IOException {
        synchronized (snapshots) {
            Snapshot cached = snapshots.get(key);
            if (cached != null && cached.fresh()) return cached;
            snapshots.remove(key);
        }
        if (probe == null) return null;
        long started = System.nanoTime();
        byte[] data = probe.directory(key.profile());
        JsonNode result = json.readTree(data);
        Snapshot loaded = new Snapshot(started,
            SynologyCatalog.parse(key.profile(), result),
            ConcurrentHashMap.newKeySet());
        synchronized (snapshots) {
            Snapshot cached = snapshots.get(key);
            if (cached != null && cached.fresh()) return cached;
            if (snapshots.size() >= 16) snapshots.remove(snapshots.keySet().iterator().next());
            snapshots.put(key, loaded);
        }
        return loaded;
    }

    private final class Session implements Lookup {

        private final Profile profile;
        private final boolean refresh;
        private Snapshot directory;
        private SynologyProbe probe;
        private Match failure;

        Session(Profile profile, boolean refresh) {
            this.profile = profile;
            this.refresh = refresh;
        }

        @Override
        public Match find(String id) {
            if (failure != null) return failure;
            boolean network =
                refresh &&
                !TransactionSynchronizationManager.isActualTransactionActive();
            if (directory == null) {
                try {
                    Route route = client.route();
                    if (network) probe = new SynologyProbe(client, route);
                    directory = snapshot(new Key(profile, route.proxy()),
                        network ? probe : null);
                } catch (IllegalArgumentException mismatch) {
                    failure = new Match(null,
                        "群晖下载中心没有与目标机型及 DSM 构建号匹配的稳定目录");
                    return failure;
                } catch (IOException unavailable) {
                    failure = new Match(null,
                        SynologyProbe.problem("群晖下载中心目录", unavailable));
                    return failure;
                } catch (ServiceException unavailable) {
                    failure = new Match(null,
                        "群晖下载中心目录不可用，请检查平台出口授权和目录大小限制");
                    return failure;
                }
            }
            if (directory == null || !directory.fresh()) return new Match(null,
                "缺少有效的群晖目录缓存，请在发布前重新分析依赖");
            File file = directory.files().get(id);
            if (file == null) return new Match(null,
                "群晖目录未提供与目标机型和 DSM 匹配的正式下载，请检查套件 ID 或启用适用的第三方源");
            if (!directory.checked().contains(id)) {
                if (!network || probe == null) return new Match(null,
                    "缺少有效的群晖下载检查记录，请重新分析依赖");
                try {
                    if (!probe.available(file)) return new Match(null,
                        "群晖下载未返回可核实的套件，请稍后重试");
                } catch (IOException unavailable) {
                    return new Match(null,
                        SynologyProbe.problem("群晖官方下载检查", unavailable));
                }
                if (!directory.fresh()) return new Match(null,
                    "群晖目录缓存已过期，请重新分析依赖");
                directory.checked().add(id);
            }
            return new Match(file.version(), null);
        }
    }
}
