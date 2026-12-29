package com.morningtider.spk.build.support;

import com.morningtider.spk.artifact.support.DsmCompatibility;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.InvalidSpkException;
import com.morningtider.spk.artifact.support.SpkDependency;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.build.dto.BuildChangelogDto;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.upstream.dto.ProjectPackageMetadata;
import com.morningtider.spk.upstream.entity.UpstreamProjectDo;
import com.morningtider.spk.upstream.support.ProjectPackageMetadataValidator;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 将上游项目的署名和平台发布信息固定到流水线修订的 INFO。
 */
public final class BuildPackageInfo {

    private static final Pattern VERSION_LINE = Pattern.compile("^[ \\t]*version[ \\t]*=.*$",
        Pattern.MULTILINE | Pattern.UNIX_LINES);
    private static final Pattern DSM_DEPENDENCY = Pattern.compile("[A-Za-z0-9_.-]{1,128}(?:(?:<=|>=|[=<>])[0-9]+(?:[.-][0-9]+)*)?");

    private BuildPackageInfo() {}

    /**
     * 合并项目字段及 DSM 展示默认值，保留配方中的其余行。
     *
     * @param info 原 INFO
     * @param project 上游项目
     * @param privateRepository 项目是否绑定了仓库凭证
     * @param publisher 平台默认发布人员
     * @param publicBase 平台公开地址
     * @param packageOverrides 打包节点中明确填写的署名是否优先
     * @return 写入流水线修订的 INFO
     */
    public static String withAttribution(String info,
        UpstreamProjectDo project,
        boolean privateRepository,
        String publisher,
        String publicBase,
        boolean packageOverrides) {
        Map<String, String> fields = inspect(info);
        ProjectPackageMetadata overrides = packageOverrides
            ? ProjectPackageMetadataValidator.validate(new ProjectPackageMetadata(fields.get("maintainer"),
                      fields.get("maintainer_url"),
                      fields.get("distributor"),
                      null,
                      null))
            : null;
        String developer = first(overrides == null ? null : overrides.developer(),
            project.getPackageDeveloper(),
            fields.get("maintainer"),
            project.getName());
        String developerUrl = publicLink(overrides == null ? null : overrides.developerUrl(),
            project.getPackageDeveloperUrl(),
            fields.get("maintainer_url"),
            privateRepository ? null : project.getRepository());
        String distributor = first(overrides == null ? null : overrides.publisher(),
            project.getPackagePublisher(),
            publisher,
            "SPK 平台");
        String catalogUrl = catalogUrl(publicBase, fields.get("package"));

        String rendered = withField(info, "maintainer", developer);
        rendered = withField(rendered, "maintainer_url", developerUrl);
        rendered = withField(rendered, "distributor", distributor);
        rendered = withField(rendered, "distributor_url", catalogUrl);
        if (fields.getOrDefault("description", "").isBlank() &&
            !fields.getOrDefault("description_chs", "").isBlank()) {
            rendered = withField(rendered,
                "description",
                fields.get("description_chs"));
        }
        String launchPath = fields.getOrDefault("adminurl", "");
        if (launchPath.startsWith("/") && !launchPath.startsWith("//")) {
            rendered = withField(rendered, "adminurl", launchPath.substring(1));
        }
        return rendered;
    }

    /** 由平台公开地址和套件标识生成发布者主页。 */
    public static String catalogUrl(String publicBase, String packageId) {
        return ProjectPackageMetadataValidator.isWebUrl(publicBase)
            ? publicBase.replaceFirst("/+$", "") + "/?package=" + packageId
            : "";
    }

    /**
     * 校验套件中心的打开入口及从属套件声明。
     *
     * @param info 经解析的套件元数据
     */
    public static void validateDsmPresentation(Map<String, String> info) {
        String port = info.getOrDefault("adminport", "");
        String protocol = info.getOrDefault("adminprotocol", "");
        String path = info.getOrDefault("adminurl", "");
        if ((!port.isEmpty() &&
                (!port.matches("[0-9]{1,5}") ||
                    Integer.parseInt(port) < 1 ||
                    Integer.parseInt(port) > 65535)) ||
            (!protocol.isEmpty() &&
                !protocol.matches("(?:https?)(?: https?)?")) ||
            (!path.isEmpty() && !isLaunchPath(path))) {
            throw new BuildException(BuildErrorCode.BUILD_DSM_LAUNCH_INVALID);
        }
        try {
            SpkDependency.parse(info.get("sspks_recommend_packages"));
        } catch (IllegalArgumentException invalid) {
            throw new BuildException(BuildErrorCode.BUILD_DSM_DEPENDENCIES_INVALID,
                invalid);
        }
        String dependencies = info.getOrDefault("install_dep_packages", "");
        if (!dependencies.isEmpty() &&
            Arrays.stream(dependencies.split(":", -1)).anyMatch(dependency -> !DSM_DEPENDENCY.matcher(dependency).matches())) {
            throw new BuildException(BuildErrorCode.BUILD_DSM_DEPENDENCIES_INVALID);
        }
    }

    /**
     * 为声明 Web 管理端口且未自行注册入口的新修订生成 DSM 主菜单标识。
     *
     * @param content 带署名的套件声明
     * @return 审批和回传校验共用的 INFO
     */
    public static String withMenu(String content) {
        Map<String, String> info = inspect(content);
        if (info.getOrDefault("adminport", "").isBlank() ||
            info.containsKey("dsmuidir") ||
            info.containsKey("dsmappname")) {
            return content;
        }
        return (content.stripTrailing() +
            "\ndsmuidir=\"sspks-ui\"\ndsmappname=\"com.sspks." +
            info.get("package") +
            "\"\n");
    }

    private static boolean isLaunchPath(String path) {
        if (path.startsWith("/") || path.contains("://")) {
            return false;
        }
        try {
            return URI.create("/" + path).getRawAuthority() == null;
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    /**
     * 检查原生套件是否声明了容器运行时依赖。
     *
     * @param info SPK 的 INFO 原文
     */
    public static void requireNativeDependencies(String info) {
        if (SpkInspector.hasContainerInfoDependency(info)) {
            throw new BuildException(BuildErrorCode.BUILD_NATIVE_CONTAINER_DEPENDENCY);
        }
    }

    /**
     * 解析构建配置中的套件 INFO。
     *
     * @param info 安装包元数据原文
     * @return 解析出的字段
     */
    public static Map<String, String> inspect(String info) {
        try {
            return SpkInspector.inspectInfo(info);
        } catch (InvalidSpkException exception) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID,
                exception);
        }
    }

    /**
     * 校验仅提供固件的旧版目标。
     *
     * @param info 经解析的套件元数据
     */
    public static void requireAcceptanceTarget(Map<String, String> info,
        String firmware) {
        requireAcceptanceTarget(info, firmware, DsmTarget.DEFAULT);
    }

    /** 校验套件对指定设备、架构及固件的支持。 */
    public static void requireAcceptanceTarget(Map<String, String> info,
        String firmware,
        DsmTarget target) {
        if (!DsmCompatibility.matches(info, firmware, target)) {
            throw new BuildException(BuildErrorCode.BUILD_DSM_TARGET_INCOMPATIBLE);
        }
    }

    /**
     * 根据配方的架构声明检查构建候选。
     *
     * @param info 审批时固定的套件声明
     */
    public static void requireConfiguredTarget(Map<String, String> info) {
        if (!DsmCompatibility.validDeclaration(info)) {
            throw new BuildException(BuildErrorCode.BUILD_DSM_TARGET_INCOMPATIBLE);
        }
    }

    /**
     * 校验回传 INFO 与审批快照一致，版本可使用任务固定的覆盖值。
     *
     * @param content 安装包内原始 INFO
     * @param approvedInfo 流水线审批时固定的声明
     * @param versionOverride 任务的版本覆盖值，可为空
     * @return 回传内容是否与任务预期一致
     */
    public static boolean matchesApprovedInfo(byte[] content,
        String approvedInfo,
        String versionOverride) {
        String expected = approvedInfo;
        if (versionOverride != null) {
            Matcher version = VERSION_LINE.matcher(approvedInfo);
            if (!version.find() || version.find()) {
                return false;
            }
            expected = version.replaceFirst("version=\"" + versionOverride + "\"");
        }
        return Arrays.equals(content,
            expected.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 只替换更新说明。按需合并人工说明，按 INFO 双引号规则转义。
     *
     * @param info 已审批的 INFO
     * @param changelog 本次生成的上游说明
     * @param versionOverride 本次实际打包版本，未覆盖时使用修订中的版本
     * @return 本次任务的 INFO 原文
     */
    // prettier-ignore
    public static String withChangelog(String info
            , BuildChangelogDto changelog
            , String versionOverride) {
        String text = changelog.text();
        Map<String, String> fields =
            text == null || changelog.appendCustom() ? inspect(info) : Map.of();
        if (text == null) {
            String name = first(fields.get("displayname"), fields.get("package"));
            String version = first(versionOverride, fields.get("version"));
            text = "本次打包的 " + name + " 版本为 " + version + "。";
        }
        String custom = changelog.appendCustom()
            ? fields.getOrDefault("changelog", "").strip()
            : "";
        if (!custom.isEmpty() && !custom.equals(text)) {
            text += "　" + custom;
        }
        return withField(info, "changelog", text);
    }

    private static String first(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.strip();
            }
        }
        return "";
    }

    private static String publicLink(String... values) {
        for (String value : values) {
            if (value != null && ProjectPackageMetadataValidator.isWebUrl(value)) {
                return value;
            }
        }
        return "";
    }

    /**
     * 用原声明为基础，仅从建议提取可展示字段。重写字段时沿用 INFO 转义，
     * 防止另一行元数据、未知字段或脚本从模型输出进入修订。
     *
     * @param original 原审批声明
     * @param proposed 模型返回的完整或局部展示信息
     * @return 保留依赖、权限和入口的声明
     */
    public static String withPresentation(String original, String proposed) {
        if (proposed == null || proposed.isBlank()) return original;
        Map<String, String> before = inspect(original);
        Map<String, String> fields = inspect(original + "\n" + proposed);
        String result = original;
        for (String key : List.of("description",
            "description_chs",
            "displayname",
            "displayname_chs",
            "maintainer",
            "maintainer_url",
            "changelog")) {
            String value = fields.get(key);
            if (value != null &&
                !value.isBlank() &&
                !value.equals(before.get(key))) {
                result = withField(result, key, value);
            }
        }
        return result;
    }

    private static String withField(String info, String key, String value) {
        Pattern field = Pattern.compile("(?m)^[ \t]*" + key + "[ \t]*=[^\r\n]*(?:\r?\n|$)");
        String base = field.matcher(info).replaceAll("").stripTrailing() + "\n";
        if (value.isEmpty()) {
            return base;
        }
        String literal = value.replaceAll("\\R", " ");
        // DSM removes double quotes when displaying INFO and opening its links.
        String escaped = literal
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("$", "\\$")
            .replace("`", "\\`");
        return base + key + "=\"" + escaped + "\"\n";
    }
}
