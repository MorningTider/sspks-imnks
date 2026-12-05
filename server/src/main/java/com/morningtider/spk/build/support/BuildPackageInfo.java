package com.morningtider.spk.build.support;

import com.morningtider.spk.artifact.support.InvalidSpkException;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.upstream.entity.UpstreamProjectDo;
import com.morningtider.spk.upstream.support.ProjectPackageMetadataValidator;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 将上游项目的署名和平台发布信息固定到流水线修订的 INFO。
 */
public final class BuildPackageInfo {

    private static final Pattern CONTAINER_DEPENDENCY = Pattern.compile("^[ \\t]*install_dep_packages[ \\t]*=[^\\r\\n]*\\b(?:ContainerManager|Docker)\\b",
        Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
    private static final Pattern VERSION_LINE = Pattern.compile("^[ \\t]*version[ \\t]*=.*$",
        Pattern.MULTILINE | Pattern.UNIX_LINES);

    private BuildPackageInfo() {}

    /**
     * 合并项目字段及默认值，保留配方中与署名无关的行。
     *
     * @param info 原 INFO
     * @param project 上游项目
     * @param privateRepository 项目是否绑定了仓库凭证
     * @param publisher 平台默认发布人员
     * @param publicBase 平台公开地址
     * @return 写入流水线修订的 INFO
     */
    public static String withAttribution(String info,
        UpstreamProjectDo project,
        boolean privateRepository,
        String publisher,
        String publicBase) {
        Map<String, String> fields;
        try {
            fields = SpkInspector.inspectInfo(info);
        } catch (InvalidSpkException exception) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID,
                exception);
        }
        String developer = first(project.getPackageDeveloper(),
            fields.get("maintainer"),
            project.getName());
        String developerUrl = publicLink(project.getPackageDeveloperUrl(),
            fields.get("maintainer_url"),
            privateRepository ? null : project.getRepository());
        String distributor = first(project.getPackagePublisher(),
            publisher,
            "SPK 平台");
        String catalogUrl = ProjectPackageMetadataValidator.isWebUrl(publicBase)
            ? publicBase.replaceFirst("/+$", "") +
              "/?package=" +
              fields.get("package")
            : "";

        String rendered = withField(info, "maintainer", developer);
        rendered = withField(rendered, "maintainer_url", developerUrl);
        rendered = withField(rendered, "distributor", distributor);
        return withField(rendered, "distributor_url", catalogUrl);
    }

    /**
     * 检查原生套件是否声明了容器运行时依赖。
     *
     * @param info SPK 的 INFO 原文
     */
    public static void requireNativeDependencies(String info) {
        if (CONTAINER_DEPENDENCY.matcher(info).find()) {
            throw new BuildException(BuildErrorCode.BUILD_NATIVE_CONTAINER_DEPENDENCY);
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
