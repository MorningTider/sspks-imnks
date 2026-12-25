package com.morningtider.spk.preflight.service.impl;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.channel.component.ChannelAccess;
import com.morningtider.spk.channel.component.ChannelAccess.Verified;
import com.morningtider.spk.channel.entity.ReleaseSubscriptionDo;
import com.morningtider.spk.channel.mapper.ReleaseChannelMapper;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DevicePackageDto;
import com.morningtider.spk.preflight.service.impl.DependencyFeedCache.Directory;
import com.morningtider.spk.preflight.service.impl.DependencyFeedCache.Entry;
import com.morningtider.spk.preflight.service.impl.PackageRequirements.Rule;
import com.morningtider.spk.source.component.SynologyDownloadCenter.Lookup;
import com.morningtider.spk.source.component.SynologyDownloadCenter.Match;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 一次评估内按套件读取真实可见的版本，每个本地制品只展开一次。
 */
final class DependencyCatalog {

    record Declarations(List<Rule> required,
        List<Rule> recommended,
        String problem,
        String warning) {
        private static final Declarations EMPTY = new Declarations(List.of(),
            List.of(),
            null,
            null);

        static Declarations error(String problem) {
            return new Declarations(List.of(), List.of(), problem, null);
        }

        static Declarations parse(Map<String, String> info,
            String ini,
            String firmware) {
            List<Rule> requires;
            try {
                requires = PackageRequirements.parse(info, ini, firmware);
            } catch (IllegalArgumentException invalid) {
                return error("无法完整解析必需依赖或冲突声明");
            }
            String problem = null;
            if (!info.getOrDefault("install_dep_services", "").isBlank() ||
                !info.getOrDefault("start_dep_services", "").isBlank()) problem = "还需人工核实 DSM 系统服务";
            try {
                return new Declarations(requires,
                    PackageRequirements.recommended(info),
                    problem,
                    null);
            } catch (IllegalArgumentException invalid) {
                return new Declarations(requires,
                    List.of(),
                    problem,
                    "推荐依赖声明格式无效，请检查 sspks_recommend_packages。");
            }
        }
    }

    record Candidate(String source,
        String version,
        SpkArtifactDto file,
        Entry external) {
        boolean installed() {
            return "INSTALLED".equals(source);
        }
    }

    record Offers(String installed,
        String stable,
        String channel,
        String pin,
        Entry external,
        boolean stale,
        List<Candidate> choices) {
        boolean acceptable(Candidate option, Rule rule) {
            String version = option.version();
            if (!PackageRequirements.numeric(version) || !rule.matches(version)) return false;
            return (installed == null ||
                option.installed() ||
                (PackageRequirements.numeric(installed) &&
                    SpkVersion.compare(version, installed) >= 0));
        }

        String missing() {
            if (stale && (installed != null || pin != null)) return "清单已超过五分钟，请刷新设备后核实已安装版本和订阅";
            if (choices.isEmpty()) return "未找到可见的兼容版本";
            return "可见版本不能同时满足约束，或需要降级";
        }
    }

    private final PackageStore store;
    private final ChannelAccess access;
    private final ReleaseChannelMapper subscriptions;
    private final DeviceDto device;
    private final String firmware;
    private final Directory external;
    private final Lookup synology;
    private final Map<String, Match> checked = new HashMap<>();
    private Set<String> reserved;
    private final Map<String, String> installed = new HashMap<>();
    private final Map<String, SpkArtifactDto> stable = new HashMap<>();
    private final Map<String, Offers> offers = new HashMap<>();
    private final Map<String, Declarations> files = new HashMap<>();
    private final Map<Entry, Declarations> externalDeclarations =
        new HashMap<>();
    private final Set<String> warnings;
    private final boolean stale;
    private long bytes = 1024L * 1024 * 1024;

    DependencyCatalog(PackageStore store,
        ChannelAccess access,
        ReleaseChannelMapper subscriptions,
        DeviceDto device,
        String firmware,
        List<SpkArtifactDto> published,
        Directory external,
        Lookup synology,
        Set<String> warnings) {
        this.store = store;
        this.access = access;
        this.subscriptions = subscriptions;
        this.device = device;
        this.firmware = firmware;
        this.external = external;
        this.synology = synology;
        this.warnings = warnings;
        this.stale =
            device != null &&
            !device.freshForAcceptance(System.currentTimeMillis());
        if (stale) warnings.add("清单已超过五分钟或采集时间异常，请重新同步。已装版和渠道不能作为本次放行依据。");
        if (external.warning() != null) warnings.add(external.warning());
        if (device != null) {
            for (DevicePackageDto pkg : device.snapshot().packages())
                installed.put(pkg.packageId(), pkg.version());
        }
        for (SpkArtifactDto item : published)
            stable.put(item.getPackageId(), item);
    }

    Offers offers(String id) {
        return offers.computeIfAbsent(id, this::load);
    }

    /** 仅为尚无公开来源的必需项查询群晖，已装版本满足时不探测外网。 */
    Offers required(String id, List<Rule> constraints) {
        Offers existing = offers(id);
        if (existing.stable() != null ||
            existing.pin() != null ||
            existing.external() != null ||
            existing
                .choices()
                .stream()
                .anyMatch(c ->
                    constraints
                        .stream()
                        .allMatch(rule -> existing.acceptable(c, rule)))) return existing;
        Match match = checked.computeIfAbsent(id, this::discover);
        if (match.version() == null) return existing;
        Entry official = new Entry("群晖下载中心", match.version(), Map.of());
        List<Candidate> choices = new ArrayList<>(existing.choices());
        choices.add(new Candidate("SYNOLOGY", match.version(), null, official));
        Offers combined = new Offers(existing.installed(),
            null,
            null,
            null,
            official,
            existing.stale(),
            List.copyOf(choices));
        offers.put(id, combined);
        return combined;
    }

    private Match discover(String id) {
        if (reserved == null) {
            reserved = new HashSet<>();
            for (String name : store.reservedPackageIds())
                reserved.add(name.toLowerCase(Locale.ROOT));
            for (String name : external.items().keySet())
                reserved.add(name.toLowerCase(Locale.ROOT));
        }
        if (reserved.contains(id.toLowerCase(Locale.ROOT))) return new Match(null,
            "该 ID 受平台保护，请先提供兼容的正式版本");
        return synology.find(id);
    }

    String missing(String id) {
        Offers current = offers(id);
        Match match = checked.get(id);
        if (match == null) return current.missing();
        if (match.problem() != null) return (current.missing() + "，" + match.problem());
        return "群晖官方版本 " + match.version() + " 不满足依赖约束或需要降级";
    }

    private Offers load(String id) {
        SpkArtifactDto item = stable.get(id);
        String current = installed.get(id);
        String official = item == null ? null : item.getVersion();
        String channel = null;
        String pinned = null;
        List<Candidate> options = new ArrayList<>();
        if (device != null) {
            for (ReleaseSubscriptionDo pin : subscriptions.list(id)) {
                if (pin.isPaused() || !device.id().equals(pin.getDeviceId())) continue;
                try {
                    access.requireDevice(pin, device);
                    Verified file = access.verify(pin.getArtifactId());
                    access.catalog(pin,
                        file,
                        device.snapshot(),
                        access.address("preview"),
                        "chs");
                    channel = pin.getChannel();
                    pinned = file.item().getVersion();
                    if (!stale) {
                        options.add(new Candidate("CHANNEL", pinned, file.item(), null));
                    }
                } catch (ServiceException invalid) {
                    warnings.add(id + " 的渠道订阅已失效或无法校验，未计入可用版本。");
                }
                break;
            }
        }
        if (item != null &&
            options
                .stream()
                .noneMatch(c -> item.getId().equals(c.file().getId()))) {
            options.add(new Candidate("STABLE", official, item, null));
        }
        Entry feed = external.items().get(id);
        if (feed != null && item == null) options.add(new Candidate("EXTERNAL", feed.version(), null, feed));
        if (current != null && !stale) {
            SpkArtifactDto match = options
                .stream()
                .filter(c -> current.equals(c.version()) && c.file() != null)
                .map(Candidate::file)
                .findFirst()
                .orElse(null);
            options.addFirst(new Candidate("INSTALLED", current, match, null));
        }
        return new Offers(current,
            official,
            channel,
            pinned,
            feed,
            stale,
            List.copyOf(options));
    }

    Declarations expand(Candidate candidate) {
        if (candidate.external() != null) {
            return externalDeclarations.computeIfAbsent(candidate.external(),
                entry ->
                    Declarations.parse(entry.declarations(), null, firmware));
        }
        if (candidate.file() == null) return Declarations.EMPTY;
        return files.computeIfAbsent(candidate.file().getId(), id ->
            read(candidate.file()));
    }

    private Declarations read(SpkArtifactDto item) {
        if (files.size() >= 32 ||
            item.getSizeBytes() == null ||
            item.getSizeBytes() > bytes) {
            return Declarations.error("超过本地依赖包数量或文件大小上限");
        }
        bytes -= item.getSizeBytes();
        try {
            SpkFileVerification verified = store.verifyFile(item.getId());
            Path file = verified.file();
            Map<String, String> info = SpkInspector.inspect(file);
            if (!item.getSha256().equals(verified.sha256()) ||
                !item.getPackageId().equals(info.get("package")) ||
                !item.getVersion().equals(info.get("version"))) return Declarations.error("本地文件与目录不一致");
            return Declarations.parse(info,
                SpkInspector.inspectDsmConfiguration(file).dependencies(),
                firmware);
        } catch (ServiceException | IOException invalid) {
            return Declarations.error("依赖 SPK 无法核对摘要或解析");
        }
    }
}
