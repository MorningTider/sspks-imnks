package com.morningtider.spk.build.toolchain;

import com.morningtider.spk.artifact.support.SpkArchitecture;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildPipelineMapper;
import com.morningtider.spk.build.service.BuildImageService;
import com.morningtider.spk.build.toolchain.TrustedToolImages.Candidate;
import com.morningtider.spk.platform.dto.AutomationSettings.Environment;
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
import org.springframework.beans.factory.annotation.Value;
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

    private static final Map<String, String> EXECUTORS = Map.ofEntries(Map.entry("npm", "npm"),
        Map.entry("pnpm", "pnpm"),
        Map.entry("yarn", "shell"),
        Map.entry("python", "python"),
        Map.entry("pip", "shell"),
        Map.entry("maven", "maven"),
        Map.entry("gradle", "shell"),
        Map.entry("go", "shell"),
        Map.entry("cargo", "shell"),
        Map.entry("dotnet", "shell"),
        Map.entry("composer", "shell"),
        Map.entry("cmake", "shell"));

    @Resource
    private PlatformSettingsService settings;

    @Resource
    private TrustedToolImages images;

    @Resource
    private BuildImageService registries;

    @Resource
    private BuildPipelineMapper pipelines;

    @Value("${SPK_TOOLCHAIN_PUBLIC_ENABLED:true}")
    private boolean publicEnabled;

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
        Environment environment) {}

    /** 最近修订上的真实锁定值。 */
    public record Pin(String revisionId,
        int position,
        String name,
        String image,
        String template,
        String lock) {}

    /** 管理员查看的可用目录。 */
    public record Overview(List<String> templates,
        List<String> registries,
        List<Pin> locks,
        List<String> automaticTemplates) {}

    /** 返回模板、实际启用的公共目录及最近五十条锁。 */
    public Overview overview() {
        List<String> templates = EXECUTORS.keySet().stream().sorted().toList();
        List<String> automatic = templates
            .stream()
            .filter(this::publicAllowed)
            .toList();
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

    private boolean publicAllowed(String template) {
        String registry = TrustedToolImages.registry(template);
        Set<String> allowed = registries.registries();
        return (publicEnabled &&
            registry != null &&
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

    /** 校验修订的模式、镜像来源及锁格式。普通步骤不得混入自动锁。 */
    public static boolean validPin(BuildPipelineStageDto step) {
        String template = step.autoToolchain();
        if (template == null) return step.toolchainLock() == null;
        if (usesClientTools(step)) return validClientPin(step);
        String repository = TrustedToolImages.repository(template);
        if (repository == null ||
            step.stepKey() == null ||
            !EXECUTORS.get(template).equals(step.executor()) ||
            step.image() == null ||
            !step
                .image()
                .matches(Pattern.quote(repository) + "@sha256:[0-9a-f]{64}") ||
            step.dependencyInput() != null ||
            step.dependencyArchiveSha256() != null) return false;
        Map<String, String> tools = versions(step.toolchainLock());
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
                    .equals(Set.of(template, TrustedToolImages.tool(template))) && step.toolchainLock().contains(";sha256="));
        }
        if (step.toolchainLock().contains(";sha256=")) return false;
        if (Set.of("pip", "python").contains(template) && tools.size() != 1) return false;
        if ("cargo".equals(template) && !tools.containsKey("cargo")) return false;
        boolean manager =
            Set.of("npm", "pnpm", "yarn").contains(template) &&
            tools.containsKey(template);
        boolean binary = step.toolchainLock().contains(";native512=");
        if (binary && !"pnpm".equals(template)) return false;
        if (manager != (step.toolchainLock().contains(";sha512=") || binary)) return false;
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

    static Map<String, String> versions(String lock) {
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
        List<ToolRequirement> tools = rules(query);
        List<Environment> available = settings
            .automation()
            .environments()
            .stream()
            .filter(e ->
                    query.platform().equals(e.platform()) &&
                    EXECUTORS.get(query.template()).equals(e.executor()) &&
                    e.tools() != null &&
                    !e.tools().isEmpty() &&
                    tools
                        .stream()
                        .allMatch(r ->
                            ToolVersions.matches(e.tools().get(r.tool()),
                                r.constraint())))
            .toList();
        if (available.size() > 1) throw new BuildException(BuildErrorCode.TOOLCHAIN_AMBIGUOUS);
        if (!available.isEmpty()) {
            Environment found = available.getFirst();
            return new Resolution(query.template(),
                query.platform(),
                found.image(),
                null,
                found.name(),
                found.tools(),
                "PRESET",
                found);
        }
        return discover(query, tools);
    }

    /** 按新提交复核原来的自动修订。手动镜像永不进入此路径。 */
    public Resolution recheck(BuildPipelineStageDto old,
        List<ToolRequirement> requirements) {
        if (!validPin(old) ||
            old.autoToolchain() == null ||
            usesClientTools(old) ||
            !publicAllowed(old.autoToolchain())) throw invalid();
        String platform = old.toolchainLock().split(";")[0];
        Query query = new Query(old.autoToolchain(),
            platform,
            ToolRequirement.forTemplate(old.autoToolchain(), requirements));
        List<ToolRequirement> needed = rules(query);
        Map<String, String> current = versions(old.toolchainLock());
        if (matches(needed, current)) return new Resolution(old.autoToolchain(),
            platform,
            old.image(),
            old.toolchainLock(),
            "",
            current,
            "LOCKED",
            null);
        return discover(query, needed);
    }

    private static List<ToolRequirement> rules(Query query) {
        if (query == null ||
            query.template() == null ||
            !EXECUTORS.containsKey(query.template()) ||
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
        if (Set.of("maven", "gradle").contains(primary) &&
            result.stream().noneMatch(r -> "jdk".equals(r.tool()))) result.add(new ToolRequirement("jdk", "*", "template"));
        if (Set.of("pnpm", "yarn", "composer", "cargo").contains(query.template()) &&
            result.stream().noneMatch(r -> query.template().equals(r.tool()))) result.add(new ToolRequirement(query.template(), "*", "template"));
        if (result
                .stream()
                .anyMatch(rule -> !ToolVersions.supported(rule.constraint()))) throw invalid();
        if (!ToolVersions.conflicts(result).isEmpty()) throw new BuildException(BuildErrorCode.TOOLCHAIN_CONFLICT);
        return result;
    }

    private static boolean matches(List<ToolRequirement> needed,
        Map<String, String> actual) {
        return needed.stream().allMatch(rule -> {
            if (!actual.containsKey(rule.tool()) &&
                Set.of("npm", "pip").contains(rule.tool()) &&
                "*".equals(rule.constraint())) return true;
            return ToolVersions.matches(actual.get(rule.tool()),
                rule.constraint());
        });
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
            if (!matches(rules, values)) continue;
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
