package com.morningtider.spk.build.toolchain;

import com.morningtider.spk.artifact.support.SpkArchitecture;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildPipelineMapper;
import com.morningtider.spk.build.service.BuildImageService;
import com.morningtider.spk.build.toolchain.TrustedToolImages.Candidate;
import com.morningtider.spk.platform.dto.AutomationSettings.Environment;
import com.morningtider.spk.platform.dto.ToolMetadata;
import com.morningtider.spk.platform.dto.ToolMetadata.Endpoint;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;

/** 自动构建只选目标架构的明确版本。手动固定镜像只按管理员登记的实际工具清单匹配。 */
@Service
public class ToolchainCatalog {

    private static final Set<String> CLIENT_TOOLS = Set.of("python",
        "git",
        "bash",
        "docker",
        "buildx");
    // 与 Worker 的 required_tools 一致，只匹配独立命令名，不执行用户脚本。
    private static final Pattern CLIENT_COMMAND = Pattern.compile("(?<![\\p{L}\\p{N}_.-])(git|python3)(?![\\p{L}\\p{N}_.-])");

    @Resource
    private LanguageRules languageRules;

    @Resource
    private PlatformSettingsService settings;

    @Resource
    private TrustedToolImages images;

    @Resource
    private ToolchainCache cache;

    @Resource
    private BuildImageService registries;

    @Resource
    private BuildPipelineMapper pipelines;

    /** 预览输入仅允许稳定版约束和固定枚举，不接受镜像地址。 */
    public record Query(String template,
        String platform,
        List<ToolRequirement> tools) {
        public Query {
            if (platform != null && !platform.startsWith("linux/")) {
                platform =
                    platform.length() <= 256
                        ? SpkArchitecture.buildPlatform(platform)
                        : null;
            }
        }
    }

    /** 可以写入修订的镜像与工具清单。 */
    public record Resolution(String template,
        String platform,
        String image,
        String lock,
        String tag,
        Map<String, String> versions,
        String source,
        Environment environment,
        ToolchainCache.Verification cache) {
        /** 兼容预设、历史锁及无需远程验证的解析结果。 */
        public Resolution(String template,
            String platform,
            String image,
            String lock,
            String tag,
            Map<String, String> versions,
            String source,
            Environment environment) {
            this(template,
                platform,
                image,
                lock,
                tag,
                versions,
                source,
                environment,
                null);
        }
    }

    /** 最近修订上的真实锁定值。 */
    public record Pin(String revisionId,
        int position,
        String name,
        String image,
        String template,
        String lock,
        String projectId,
        String projectName,
        String workDirectory,
        String status) {}

    /** 管理员查看的可用目录。 */
    public record Overview(List<String> templates,
        List<String> registries,
        List<Pin> locks,
        List<String> automaticTemplates) {}

    /** 返回模板、实际启用的公共目录及最近五十条锁。 */
    public Overview overview() {
        Map<String, LanguageRules.Rule> configured = configured();
        List<String> templates = templates(configured);
        List<String> automatic = automatic(templates, configured);
        return new Overview(templates,
            automatic
                .stream()
                .map(TrustedToolImages::registry)
                .distinct()
                .sorted()
                .toList(),
            pipelines.recentToolchains(),
            automatic);
    }

    List<String> automaticTemplates(Map<String, LanguageRules.Rule> configured) {
        return automatic(templates(configured), configured);
    }

    private List<String> templates(Map<String, LanguageRules.Rule> configured) {
        return Stream.concat(ToolchainDefinitions.BUILTINS.keySet().stream(),
            configured.keySet().stream())
            .distinct()
            .filter(name ->
                    !configured.containsKey(name) ||
                    configured.get(name).enabled())
            .sorted()
            .toList();
    }

    private List<String> automatic(List<String> templates,
        Map<String, LanguageRules.Rule> configured) {
        return settings.operations().toolchainPublicEnabled()
            ? templates
                  .stream()
                  .filter(name ->
                          !configured.containsKey(name) ||
                          configured.get(name).preset().isBlank())
                  .filter(this::registryAllowed)
                  .toList()
            : List.of();
    }

    boolean publicAllowed(String template) {
        return (settings.operations().toolchainPublicEnabled() &&
            registryAllowed(template));
    }

    private boolean registryAllowed(String template) {
        String registry = TrustedToolImages.registry(template);
        Set<String> allowed = registries.registries();
        return (registry != null &&
            (allowed.isEmpty() || allowed.contains(registry)));
    }

    /**
     * 重新核对当前模板允许使用的镜像源，避免跨注册表复用历史授权。
     *
     * @param template 自动工具链模板名
     */
    public void requirePublic(String template) {
        if (!publicAllowed(template)) throw new BuildException(BuildErrorCode.TOOLCHAIN_UNAVAILABLE);
    }

    /**
     * 判断是否由固定客户端镜像提供脚本所需工具。
     *
     * @param step 构建步骤
     * @return 是否只在本地镜像中核验工具
     */
    public static boolean usesClientTools(BuildPipelineStageDto step) {
        return ("script".equals(step.autoToolchain()) ||
            "buildkit".equals(step.autoToolchain()));
    }

    private static boolean validClientPin(BuildPipelineStageDto step) {
        boolean buildkit = "buildkit".equals(step.autoToolchain());
        String lock = step.toolchainLock();
        Map<String, String> tools = versions(lock);
        if (step.stepKey() == null ||
            step.command().isBlank() ||
            !(buildkit ? "buildkit-shell" : "shell").equals(step.executor()) ||
            step.image() == null ||
            !step.image().matches("sha256:[0-9a-f]{64}") ||
            !tools.containsKey("bash") ||
            !CLIENT_TOOLS.containsAll(tools.keySet()) ||
            lock.contains(";sha256=") ||
            lock.contains(";sha512=") ||
            lock.contains(";native512=") ||
            (buildkit &&
                (!tools.containsKey("docker") || !tools.containsKey("buildx")))) return false;
        Matcher commands = CLIENT_COMMAND.matcher(step.command());
        while (commands.find()) {
            String tool = "python3".equals(commands.group()) ? "python" : "git";
            if (!tools.containsKey(tool)) return false;
        }
        return true;
    }

    private static final String PRESET_PREFIX = "preset:";

    /**
     * 识别按管理员预设自动选型的阶段。原来直接固定的镜像保持原语义。
     *
     * @param step 构建阶段
     * @return 是否保留了自动预设来源
     */
    public static boolean usesPreset(BuildPipelineStageDto step) {
        return (step.autoToolchain() != null &&
            step.autoToolchain().startsWith(PRESET_PREFIX));
    }

    /**
     * 获取源码分析所用模板，不包含工具环境来源。
     *
     * @param step 构建阶段
     * @return 构建模板标识
     */
    public static String sourceTemplate(BuildPipelineStageDto step) {
        return usesPreset(step)
            ? step.autoToolchain().substring(PRESET_PREFIX.length())
            : step.autoToolchain();
    }

    private static String presetLock(String template, Environment environment) {
        if ((environment.dependency() != null &&
                !environment.dependency().isBlank()) ||
            environment.platform() == null ||
            environment.tools() == null) return null;
        List<ToolRequirement> declared = new TreeMap<>(environment.tools())
            .entrySet()
            .stream()
            .map(entry ->
                new ToolRequirement(entry.getKey(), entry.getValue(), "preset"))
            .toList();
        StringBuilder lock = new StringBuilder(environment.platform());
        for (ToolRequirement tool : ToolRequirement.forTemplate(template,
            declared)) {
            lock.append(';')
                .append(tool.tool())
                .append('=')
                .append(tool.constraint());
        }
        return lock.toString();
    }

    /**
     * 保存时从当前授权的预设复算锁，拒绝伪造工具、平台及镜像组合。
     *
     * @param step 自动匹配预设的构建步骤
     * @param environments 本次保存读取的环境快照
     * @return 归档、已删除预设或已变更的工具版本均不能新建锁
     */
    public static boolean presetExists(BuildPipelineStageDto step,
        List<Environment> environments) {
        return environments
            .stream()
            .anyMatch(environment ->
                    step.executor().equals(environment.executor()) &&
                    step.image().equals(environment.image()) &&
                    step.equals(bind(step,
                            environment.image(),
                            presetLock(sourceTemplate(step), environment),
                            environment)));
    }

    /**
     * 自动派生只替换工具镜像和版本，资源上限逐项取旧审批值与新预设中的较小值。
     *
     * @param old 原审批步骤
     * @param selected 工具重选结果
     * @return 绑定新工具的步骤
     */
    public static BuildPipelineStageDto bind(BuildPipelineStageDto old,
        Resolution selected) {
        return bind(old,
            selected.image(),
            selected.lock(),
            selected.environment());
    }

    private static Integer limit(Integer approved, Integer preset) {
        if (approved == null) return preset;
        if (preset == null) return approved;
        return Math.min(approved, preset);
    }

    private static BuildPipelineStageDto bind(BuildPipelineStageDto old,
        String image,
        String lock,
        Environment preset) {
        return new BuildPipelineStageDto(old.name(),
            image,
            old.workDirectory(),
            old.command(),
            old.artifactPath(),
            old.executor(),
            old.stepKey(),
            old.inputSteps(),
            old.dependencyArchiveSha256(),
            old.dependencyInput(),
            limit(old.timeoutSeconds(),
                preset == null ? null : preset.timeoutSeconds()),
            limit(old.cpuPercent(),
                preset == null ? null : preset.cpuPercent()),
            limit(old.memoryMiB(), preset == null ? null : preset.memoryMiB()),
            limit(old.pids(), preset == null ? null : preset.pids()),
            limit(old.tmpMiB(), preset == null ? null : preset.tmpMiB()),
            limit(old.fileMiB(), preset == null ? null : preset.fileMiB()),
            old.autoToolchain(),
            lock);
    }

    /** 校验修订的模式、镜像来源及锁格式。普通步骤不得混入自动锁。 */
    public static boolean validPin(BuildPipelineStageDto step) {
        String template = step.autoToolchain();
        if (template == null) return step.toolchainLock() == null;
        if (usesClientTools(step)) return validClientPin(step);
        String source = sourceTemplate(step);
        if (step.stepKey() == null ||
            step.dependencyInput() != null ||
            step.dependencyArchiveSha256() != null ||
            step.executor() == null ||
            ToolchainDefinitions.find(source) == null ||
            !step
                .executor()
                .equals(ToolchainDefinitions.find(source).executor())) return false;
        if (usesPreset(step)) {
            Map<String, String> pinned = versions(step.toolchainLock());
            return (step.image() != null &&
                !pinned.isEmpty() &&
                matches(source,
                    rules(new Query(source,
                            step.toolchainLock().split(";")[0],
                            List.of())),
                    pinned));
        }
        return validLock(template, step.image(), step.toolchainLock());
    }

    static boolean validLock(String template, String image, String lock) {
        String repository = TrustedToolImages.repository(template);
        if (repository == null ||
            image == null ||
            !image.matches(Pattern.quote(repository) + "@sha256:[0-9a-f]{64}")) return false;
        Map<String, String> tools = versions(lock);
        if (!tools.containsKey(TrustedToolImages.tool(template))) return false;
        if (Set.of("composer", "cmake", "dotnet").contains(template) &&
            tools
                .values()
                .stream()
                .anyMatch(version ->
                        !version.matches("[0-9]{1,8}(?:[.][0-9]{1,8}){2}"))) return false;
        if (Set.of("composer", "cmake").contains(template)) {
            return (tools
                    .keySet()
                    .equals(Set.of(template, TrustedToolImages.tool(template))) && lock.contains(";sha256="));
        }
        if (lock.contains(";sha256=")) return false;
        if (Set.of("pip", "python").contains(template) && tools.size() != 1) return false;
        if ("cargo".equals(template) && !tools.containsKey("cargo")) return false;
        boolean manager =
            Set.of("npm", "pnpm", "yarn").contains(template) &&
            tools.containsKey(template);
        boolean binary = lock.contains(";native512=");
        if (binary && !"pnpm".equals(template)) return false;
        if (manager != (lock.contains(";sha512=") || binary)) return false;
        if (Set.of("pnpm", "yarn").contains(template) &&
            !tools.containsKey(template)) return false;
        if (Set.of("maven", "gradle").contains(template) &&
            !tools.containsKey("jdk")) return false;
        return (ToolRequirement.forTemplate(template,
                tools
                    .keySet()
                    .stream()
                    .map(name -> new ToolRequirement(name, "*", ""))
                    .toList()).size() == tools.size());
    }

    /**
     * 从有效的环境锁中提取版本，排除附加文件的校验值。
     *
     * @param lock 步骤版本锁
     * @return 工具到版本的映射，格式不正确时为空
     */
    public static Map<String, String> versions(String lock) {
        if (lock == null ||
            lock.length() > 480 ||
            !lock.matches("linux/(amd64|arm64)(;[a-z][a-z0-9_-]{0,24}=[0-9]{1,8}([.][0-9]{1,8}){0,3}){1,10}(;(?:sha256=[0-9a-f]{64}|(sha512|native512)=[0-9a-f]{128}))?")) return Map.of();
        Map<String, String> values = new TreeMap<>();
        for (String pair : lock.substring(lock.indexOf(';') + 1).split(";")) {
            if (pair.startsWith("sha256=") ||
                pair.startsWith("sha512=") ||
                pair.startsWith("native512=")) {
                if (pair.substring(pair.indexOf('=') + 1).length() < 64) return Map.of();
                continue;
            }
            String[] parts = pair.split("=");
            if (values.put(parts[0], parts[1]) != null) return Map.of();
        }
        return values;
    }

    /** 为新接入的项目优先匹配兼容的管理员环境，再按版本约束查询可信目录。 */
    public Resolution resolve(Query query) {
        return resolve(query, false);
    }

    /**
     * 预设匹配优先。强制刷新时公共目录必须完成在线校验。
     *
     * @param query 模板和工具声明
     * @param refresh 是否忽略历史结果
     * @return 已匹配的环境及其核验信息
     */
    public Resolution resolve(Query query, boolean refresh) {
        LanguageRules.Rule preference = preference(query);
        List<ToolRequirement> tools = constrained(query, preference);
        Resolution selected = preset(query, tools, false, preference);
        return selected != null ? selected : cached(query, tools, refresh);
    }

    private Map<String, LanguageRules.Rule> configured() {
        return languageRules == null ? Map.of() : languageRules.current();
    }

    private LanguageRules.Rule preference(Query query) {
        if (query == null || query.template() == null) throw invalid();
        LanguageRules.Rule preference = configured().get(query.template());
        if ((preference != null && !preference.enabled()) ||
            (preference == null &&
                ToolchainDefinitions.managed(query.template()))) throw invalid();
        return preference;
    }

    private List<ToolRequirement> constrained(Query query,
        LanguageRules.Rule preference) {
        List<ToolRequirement> all = rules(query);
        if (preference != null && !"*".equals(preference.constraint())) {
            all.add(new ToolRequirement(TrustedToolImages.tool(query.template()),
                    preference.constraint(),
                    "platform"));
            if (!ToolVersions.conflicts(all).isEmpty()) throw new BuildException(BuildErrorCode.TOOLCHAIN_CONFLICT);
        }
        return all;
    }

    private List<Environment> candidates(Query query,
        List<ToolRequirement> tools,
        boolean automaticOnly,
        LanguageRules.Rule preference) {
        boolean bound = preference != null && !preference.preset().isBlank();
        return settings
            .automation()
            .environments()
            .stream()
            .filter(e ->
                    (!bound || preference.preset().equals(e.name())) &&
                    ((!automaticOnly && !bound) ||
                        e.dependency() == null ||
                        e.dependency().isBlank()) &&
                    query.platform().equals(e.platform()) &&
                    ToolchainDefinitions.find(query.template())
                        .executor()
                        .equals(e.executor()) &&
                    e.tools() != null &&
                    !e.tools().isEmpty() &&
                    matches(query.template(), tools, e.tools()))
            .toList();
    }

    /** 已登记的查询路径，不返回代理地址。 */
    public record Directory(String label, String host, String route) {}

    /** 仅使用当前设置和本地数据给出可选项。 */
    public record Options(List<String> presets,
        ToolchainCache.Verification cache,
        List<Directory> directories) {}

    /**
     * 按实际匹配条件枚举预设、缓存和查询顺序，不发起远端请求。
     * @param query 模板、平台和版本要求
     * @return 可用来源和缓存时效
     */
    public Options options(Query query) {
        LanguageRules.Rule preference = preference(query);
        List<ToolRequirement> tools = constrained(query, preference);
        List<String> presets = candidates(query, tools, false, preference)
            .stream()
            .map(Environment::name)
            .toList();
        if ((preference != null && !preference.preset().isBlank()) ||
            !publicAllowed(query.template())) return new Options(presets, null, List.of());
        TrustedToolImages.Access access = images.access(query.template());
        List<Directory> paths = new ArrayList<>();
        paths.add(new Directory("镜像版本", access.origin(), access.route()));
        for (MirrorCatalog.Endpoint alternate : access.fallbacks())
            paths.add(new Directory("备用镜像站", alternate.host(), access.route()));
        for (ToolMetadata item : ToolMetadata.values()) {
            if (!item.supports(query.template())) continue;
            if ("npm".equals(query.template()) &&
                tools
                    .stream()
                    .noneMatch(rule ->
                            "npm".equals(rule.tool()) &&
                            !"*".equals(rule.constraint()))) continue;
            String origin = item.ecosystem().origin();
            String label = item.ecosystem().label();
            List<Endpoint> routes = access
                .metadata()
                .stream()
                .filter(endpoint -> origin.equals(endpoint.origin()))
                .toList();
            if (routes.isEmpty()) paths.add(new Directory(label, origin, access.route()));
            for (Endpoint endpoint : routes)
                paths.add(new Directory(label, endpoint.base(), endpoint.route()));
        }
        return new Options(presets, cache.preview(query, tools, access), paths);
    }

    private Resolution preset(Query query,
        List<ToolRequirement> tools,
        boolean automaticOnly,
        LanguageRules.Rule preference) {
        boolean bound = preference != null && !preference.preset().isBlank();
        List<Environment> available = candidates(query,
            tools,
            automaticOnly,
            preference);
        if (available.isEmpty() && bound) throw new BuildException(BuildErrorCode.TOOLCHAIN_PRESET_MISSING);
        if (available.size() > 1) throw new BuildException(BuildErrorCode.TOOLCHAIN_AMBIGUOUS);
        if (!available.isEmpty()) {
            Environment found = available.getFirst();
            return new Resolution(query.template(),
                query.platform(),
                found.image(),
                presetLock(query.template(), found),
                found.name(),
                found.tools(),
                "PRESET",
                found);
        }
        return null;
    }

    /** 按新提交复核原来的自动修订。手动镜像永不进入此路径。 */
    public Resolution recheck(BuildPipelineStageDto old,
        List<ToolRequirement> requirements) {
        if (!validPin(old) ||
            old.autoToolchain() == null ||
            usesClientTools(old) ||
            (!usesPreset(old) && !publicAllowed(old.autoToolchain()))) throw invalid();
        String platform = old.toolchainLock().split(";")[0];
        String template = sourceTemplate(old);
        Query query = new Query(template,
            platform,
            ToolRequirement.forTemplate(template, requirements));
        LanguageRules.Rule preference = preference(query);
        List<ToolRequirement> needed = constrained(query, preference);
        if (preference != null && !preference.preset().isBlank()) {
            if (!usesPreset(old)) throw invalid();
            return preset(query, needed, true, preference);
        }
        Map<String, String> current = versions(old.toolchainLock());
        if (matches(template, needed, current)) return new Resolution(template,
            platform,
            old.image(),
            old.toolchainLock(),
            "",
            current,
            "LOCKED",
            null);
        if (usesPreset(old)) {
            // 既有本地预设仅可替换为受信的同类预设，不能隐式获得公共下载权限。
            Resolution selected = preset(query, needed, true, preference);
            if (selected == null) throw new BuildException(BuildErrorCode.TOOLCHAIN_PRESET_MISSING);
            return selected;
        }
        return cached(query, needed, false);
    }

    private static List<ToolRequirement> rules(Query query) {
        if (query == null ||
            query.template() == null ||
            ToolchainDefinitions.find(query.template()) == null ||
            query.platform() == null ||
            !query.platform().matches("linux/(amd64|arm64)") ||
            query.tools() == null ||
            query.tools().size() > 64) throw invalid();
        for (ToolRequirement rule : query.tools()) {
            if (rule == null ||
                rule.tool() == null ||
                rule.constraint() == null ||
                rule.constraint().isBlank() ||
                rule.constraint().length() > 180 ||
                !rule
                    .constraint()
                    .matches("[vV0-9a-zA-Z*~,|!^<>=.()\\[\\] +\\-]+")) throw invalid();
        }
        List<ToolRequirement> result = new ArrayList<>(ToolRequirement.forTemplate(query.template(), query.tools()));
        if (result.size() != query.tools().size()) throw invalid();
        String primary = "cmake".equals(query.template())
            ? "cmake"
            : TrustedToolImages.tool(query.template());
        if (result.stream().noneMatch(r -> primary.equals(r.tool()))) result.add(new ToolRequirement(primary, "*", "template"));
        if (!ToolchainDefinitions.managed(query.template()) &&
            Set.of("maven", "gradle").contains(primary) &&
            result.stream().noneMatch(r -> "jdk".equals(r.tool()))) result.add(new ToolRequirement("jdk", "*", "template"));
        if (Set.of("pnpm", "yarn", "composer", "cargo").contains(query.template()) &&
            result.stream().noneMatch(r -> query.template().equals(r.tool()))) result.add(new ToolRequirement(query.template(), "*", "template"));
        if (result
                .stream()
                .anyMatch(rule -> !ToolVersions.supported(rule.constraint()))) throw invalid();
        if (!ToolVersions.conflicts(result).isEmpty()) throw new BuildException(BuildErrorCode.TOOLCHAIN_CONFLICT);
        return result;
    }

    static boolean matches(String template,
        List<ToolRequirement> needed,
        Map<String, String> actual) {
        // 随运行时提供的默认工具可不单独锁版本。自定义同名工具及具体版本要求仍须匹配。
        ToolchainDefinitions.Definition definition = ToolchainDefinitions.find(template);
        return needed.stream().allMatch(rule -> {
            if (!actual.containsKey(rule.tool()) &&
                definition.defaults().contains(rule.tool()) &&
                !definition.required().contains(rule.tool()) &&
                "*".equals(rule.constraint())) return true;
            return ToolVersions.matchesLock(template,
                actual.get(rule.tool()),
                rule.constraint());
        });
    }

    private Resolution cached(Query query,
        List<ToolRequirement> rules,
        boolean refresh) {
        requirePublic(query.template());
        return cache.resolve(query, rules, refresh, () ->
            discover(query, rules));
    }

    private Resolution discover(Query query, List<ToolRequirement> rules) {
        String template = query.template();
        requirePublic(template);
        if ("cmake".equals(template) &&
            rules.stream().anyMatch(r -> "clang".equals(r.tool()))) throw new BuildException(BuildErrorCode.TOOLCHAIN_UNAVAILABLE);
        String primary = TrustedToolImages.tool(template);
        List<Candidate> candidates = new ArrayList<>(images.releases(template, query.platform(), rules));
        candidates.sort(Comparator.comparing((Candidate c) -> c.versions().get(primary),
                ToolVersions::compare)
                .reversed()
                .thenComparingInt(c -> c.tag().length())
                .thenComparing(Candidate::tag));
        for (Candidate candidate : candidates) {
            Map<String, String> values = new TreeMap<>(candidate.versions());
            TrustedToolImages.Supplement supplement = null;
            if ("cmake".equals(template) || "composer".equals(template)) {
                supplement = "cmake".equals(template)
                    ? images.cmake(query.platform(), rules)
                    : images.composer(values.get("php"), rules);
                if (supplement == null) {
                    if ("cmake".equals(template)) break;
                    continue;
                }
                values.put(template, supplement.version());
            }
            TrustedToolImages.Manager manager = null;
            if ("node".equals(primary) &&
                (!"npm".equals(template) ||
                    rules
                        .stream()
                        .anyMatch(r ->
                                "npm".equals(r.tool()) &&
                                !"*".equals(r.constraint())))) {
                manager = images.nodeManager(template,
                    rules,
                    values.get("node"),
                    query.platform());
                if (manager == null) continue;
                values.put(template, manager.version());
            }
            if (!matches(template, rules, values)) continue;
            StringBuilder lock = new StringBuilder(query.platform());
            values.forEach((key, value) ->
                lock.append(';').append(key).append('=').append(value));
            if (manager != null) lock.append(manager.nativeBinary() ? ";native512=" : ";sha512=").append(manager.sha512());
            if (supplement != null) lock.append(";sha256=").append(supplement.sha256());
            return new Resolution(template,
                query.platform(),
                candidate.image(),
                lock.toString(),
                candidate.tag(),
                Map.copyOf(values),
                "REGISTRY",
                null);
        }
        throw new BuildException(BuildErrorCode.TOOLCHAIN_UNAVAILABLE);
    }

    private static BuildException invalid() {
        return new BuildException(BuildErrorCode.TOOLCHAIN_REQUIREMENT);
    }
}
