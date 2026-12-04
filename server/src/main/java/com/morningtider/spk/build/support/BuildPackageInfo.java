package com.morningtider.spk.build.support;

import com.morningtider.spk.artifact.support.InvalidSpkException;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.upstream.entity.UpstreamProjectDo;
import com.morningtider.spk.upstream.support.ProjectPackageMetadataValidator;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 将上游项目的署名和平台发布信息固定到流水线修订的 INFO。
 */
public final class BuildPackageInfo {

    private static final Pattern CONTAINER_DEPENDENCY = Pattern.compile("\\b(?:ContainerManager|Docker)\\b",
        Pattern.CASE_INSENSITIVE);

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
     * @param info 从 SPK INFO 解析的字段
     */
    public static void requireNativeDependencies(Map<String, String> info) {
        if (CONTAINER_DEPENDENCY.matcher(info.getOrDefault("install_dep_packages", "")).find()) {
            throw new BuildException(BuildErrorCode.BUILD_NATIVE_CONTAINER_DEPENDENCY);
        }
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
        if (!literal.contains("'")) {
            return base + key + "='" + literal + "'\n";
        }
        String escaped = literal
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("$", "\\$")
            .replace("`", "\\`");
        return base + key + "=\"" + escaped + "\"\n";
    }
}
