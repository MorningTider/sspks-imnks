package com.morningtider.spk.build.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 随组包修订审批的升级策略。未填写扩展规则时保持原有快照和 HTTP 检查行为。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record BuildUpgradePolicyDto(List<String> paths,
    Integer healthPort,
    String healthPath,
    Rules rules) {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern PATH = Pattern.compile("(?:[A-Za-z0-9_][A-Za-z0-9_.-]*/)*(?:[A-Za-z0-9_][A-Za-z0-9_.-]*|\\*\\.[A-Za-z0-9_-]+)");
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}");
    private static final Pattern DB_IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z_0-9]{0,62}");
    private static final Pattern FIELD = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)*");

    /** 升级前的冲突检查、可选路径和就绪检查条件。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Rules(List<String> optionalPaths,
        List<Integer> checkPorts,
        List<String> conflictPackages,
        String migrationMarker,
        Boolean usePackagePort,
        String healthStatuses,
        String versionField,
        String versionMode,
        Integer attempts,
        ScriptBackup scriptBackup,
        Lifecycle lifecycle,
        Database database) implements ClosedFields {}

    /**
     * 数据库一致性备份和验收。连接配置名指向设备本地文件，不接收凭证、连接串或 SQL。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Database(String engine,
        String file,
        String name,
        String profile,
        String restoreProfile,
        List<DatabaseCheck> checks) implements ClosedFields {}

    /**
     * 对比行数，并按需校验单条记录的存在性与指定列摘要。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DatabaseCheck(String table,
        Integer minimumRows,
        String keyColumn,
        Integer keyValue,
        String valueColumn) implements ClosedFields {}

    /**
     * 套件目录、空间、升级路径及启停、恢复和卸载约束。
     * 可选项仅在当前组包修订显式启用时生效。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Lifecycle(Integer minimumFreeMiB,
        String minimumVersion,
        List<String> persistentPaths,
        Boolean protectUninstall,
        Boolean verifyStart,
        Boolean verifyStop,
        Boolean allowRestore,
        Boolean restoreOnStartFailure) implements ClosedFields {}

    /** 原升级脚本创建的归档或通过标记文件指向的目录。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ScriptBackup(String archive,
        String pointer,
        String pointerField,
        String parent,
        List<String> requiredEntries,
        List<String> optionalEntries) implements ClosedFields {}

    /** 未识别的字段可能导致跳过检查，需要在审批前拒绝。 */
    public interface ClosedFields {
        /**
         * 拒绝未知字段。
         *
         * @param name 字段名
         * @param value 字段值
         */
        @JsonAnySetter
        default void reject(String name, Object value) {
            throw invalid();
        }
    }

    /**
     * 拒绝未知的策略字段。
     *
     * @param name 字段名
     * @param value 字段值
     */
    @JsonAnySetter
    public void reject(String name, Object value) {
        throw invalid();
    }

    /**
     * 获取本次修订扩展规则的持久化内容。
     *
     * @return 规则 JSON，空值表示未使用扩展规则
     */
    public String rulesJson() {
        try {
            return rules == null ? null : JSON.writeValueAsString(rules);
        } catch (JsonProcessingException exception) {
            throw new BuildException(BuildErrorCode.BUILD_UPGRADE_POLICY_INVALID,
                exception);
        }
    }

    /**
     * 从旧版快照字段与当前修订的扩展规则还原完整策略。
     *
     * @param paths 换行分隔的必选路径
     * @param port 就绪检查端口
     * @param path 就绪检查路径
     * @param json 可选的扩展规则
     * @return 已校验的策略
     */
    public static BuildUpgradePolicyDto restore(String paths,
        Integer port,
        String path,
        String json) {
        try {
            BuildUpgradePolicyDto policy = new BuildUpgradePolicyDto(paths.isEmpty() ? List.of() : List.of(paths.split("\n")),
                port,
                path,
                json == null ? null : JSON.readValue(json, Rules.class));
            policy.validate();
            return policy;
        } catch (JsonProcessingException exception) {
            throw new BuildException(BuildErrorCode.BUILD_UPGRADE_POLICY_INVALID,
                exception);
        }
    }

    private static BuildException invalid() {
        return new BuildException(BuildErrorCode.BUILD_UPGRADE_POLICY_INVALID);
    }

    private static boolean matches(String value, Pattern pattern) {
        return (value != null &&
            value.length() <= 240 &&
            pattern.matcher(value).matches());
    }

    private static boolean port(Integer value) {
        return value != null && value >= 1 && value <= 65535;
    }

    private static <T> List<T> checked(List<T> values, Predicate<T> valid) {
        if (values == null) return List.of();
        if (values.size() > 32 ||
            !values.stream().allMatch(valid) ||
            values.stream().distinct().count() != values.size()) {
            throw invalid();
        }
        return values;
    }

    /**
     * 校验数据路径、端口、冲突条件和清理边界。
     *
     * @throws BuildException 配置不完整或包含越界路径
     */
    public void validate() {
        if (paths == null ||
            (healthPort == null
                ? healthPath != null
                : !port(healthPort) ||
                  healthPath == null ||
                  !healthPath.matches("/[A-Za-z0-9_./~-]{0,199}") ||
                  healthPath.startsWith("//"))) {
            throw invalid();
        }
        checked(paths, p -> matches(p, PATH));
        if (rules == null) {
            if (paths.isEmpty() && healthPort == null) throw invalid();
            return;
        }
        List<String> optional = checked(rules.optionalPaths(), p ->
            matches(p, PATH));
        List<Integer> ports = checked(rules.checkPorts(),
            BuildUpgradePolicyDto::port);
        List<String> conflicts = checked(rules.conflictPackages(), p ->
            matches(p, NAME));
        String marker = rules.migrationMarker();
        if (paths.size() + optional.size() > 32 ||
            optional.stream().anyMatch(paths::contains) ||
            (paths.isEmpty() &&
                (!optional.isEmpty() ||
                    (ports.isEmpty() &&
                        conflicts.isEmpty() &&
                        rules.scriptBackup() == null &&
                        rules.database() == null &&
                        rules.lifecycle() == null &&
                        healthPort == null))) ||
            (marker != null &&
                (conflicts.isEmpty() ||
                    !matches(marker, PATH) ||
                    marker.contains("*")))) {
            throw invalid();
        }
        validateHealth();
        if (rules.lifecycle() != null) validateLifecycle(rules.lifecycle());
        if (rules.database() != null) validateDatabase(rules.database(),
            optional);
        if (rules.scriptBackup() != null) validateBackup(rules.scriptBackup());
    }

    private void validateLifecycle(Lifecycle lifecycle) {
        List<String> directories = checked(lifecycle.persistentPaths(),
            path -> matches(path, PATH) && !path.contains("*"));
        if (Boolean.TRUE.equals(lifecycle.restoreOnStartFailure()) &&
            (!Boolean.TRUE.equals(lifecycle.allowRestore()) ||
                !Boolean.TRUE.equals(lifecycle.verifyStart()) ||
                paths.size() != 1 ||
                !matches(paths.getFirst(), NAME) ||
                (rules.optionalPaths() != null &&
                    !rules.optionalPaths().isEmpty()) ||
                rules.scriptBackup() != null ||
                rules.database() != null)) {
            throw invalid();
        }
        if ((lifecycle.minimumFreeMiB() != null &&
                lifecycle.minimumFreeMiB() < 1) ||
            (lifecycle.minimumVersion() != null &&
                (lifecycle.minimumVersion().length() > 240 ||
                    !SpkVersion.isNumeric(lifecycle.minimumVersion()))) ||
            (Boolean.TRUE.equals(lifecycle.protectUninstall()) &&
                directories.isEmpty()) ||
            (Boolean.TRUE.equals(lifecycle.allowRestore()) &&
                paths.isEmpty() &&
                rules.database() == null) ||
            (directories.isEmpty() &&
                lifecycle.minimumVersion() == null &&
                lifecycle.minimumFreeMiB() == null &&
                !Boolean.TRUE.equals(lifecycle.verifyStart()) &&
                !Boolean.TRUE.equals(lifecycle.verifyStop()) &&
                !Boolean.TRUE.equals(lifecycle.allowRestore()))) {
            throw invalid();
        }
    }

    private void validateDatabase(Database database, List<String> optional) {
        if ("SQLITE".equals(database.engine())) {
            String file = database.file();
            if (!matches(file, PATH) ||
                file.contains("*") ||
                database.name() != null ||
                database.profile() != null ||
                database.restoreProfile() != null ||
                Stream.concat(paths.stream(), optional.stream()).anyMatch(path -> snapshotIncludesDatabase(path, file))) {
                throw invalid();
            }
        } else {
            boolean restore =
                rules.lifecycle() != null &&
                Boolean.TRUE.equals(rules.lifecycle().allowRestore());
            if (!("POSTGRESQL".equals(database.engine()) ||
                    "MYSQL".equals(database.engine())) ||
                database.file() != null ||
                !matches(database.name(), DB_IDENTIFIER) ||
                !matches(database.profile(), DB_IDENTIFIER) ||
                (restore
                    ? !matches(database.restoreProfile(), DB_IDENTIFIER) ||
                      database.profile().equals(database.restoreProfile())
                    : database.restoreProfile() != null)) {
                throw invalid();
            }
        }
        if (database.checks() == null ||
            database.checks().isEmpty() ||
            database.checks().size() > 16) {
            throw invalid();
        }
        for (DatabaseCheck check : database.checks()) {
            if (check == null ||
                !matches(check.table(), DB_IDENTIFIER) ||
                (check.minimumRows() != null && check.minimumRows() < 0) ||
                (check.keyColumn() == null) != (check.keyValue() == null) ||
                (check.keyColumn() != null &&
                    (!matches(check.keyColumn(), DB_IDENTIFIER) ||
                        check.keyValue() < 0)) ||
                (check.valueColumn() != null &&
                    (check.keyColumn() == null ||
                        !matches(check.valueColumn(), DB_IDENTIFIER)))) {
                throw invalid();
            }
        }
    }

    private static boolean snapshotIncludesDatabase(String path, String file) {
        int star = path.indexOf('*');
        String pattern =
            star < 0
                ? Pattern.quote(path)
                : Pattern.quote(path.substring(0, star)) +
                  "[^/]*" +
                  Pattern.quote(path.substring(star + 1));
        return Stream.of("", "-wal", "-shm", "-journal").anyMatch(suffix ->
            (file + suffix).matches(pattern + "(?:/.*)?"));
    }

    private void validateHealth() {
        if ((healthPort == null &&
                (rules.usePackagePort() != null ||
                    rules.healthStatuses() != null ||
                    rules.versionField() != null ||
                    rules.versionMode() != null)) ||
            (rules.versionField() != null &&
                !matches(rules.versionField(), FIELD)) ||
            (rules.versionMode() != null &&
                (rules.versionField() == null ||
                    !List.of("PACKAGE", "APPLICATION").contains(rules.versionMode()))) ||
            (rules.attempts() != null &&
                (rules.attempts() < 1 || rules.attempts() > 300))) {
            throw invalid();
        }
        if (rules.healthStatuses() != null) {
            if (rules.healthStatuses().length() > 128) throw invalid();
            for (String range : rules.healthStatuses().split(",", -1)) {
                if (!range.matches("[1-5][0-9]{2}(-[1-5][0-9]{2})?") ||
                    (range.length() > 3 &&
                        range.substring(0, 3).compareTo(range.substring(4)) > 0)) {
                    throw invalid();
                }
            }
        }
    }

    private void validateBackup(ScriptBackup backup) {
        List<String> required = checked(backup.requiredEntries(), p ->
            matches(p, NAME));
        List<String> optional = checked(backup.optionalEntries(), p ->
            matches(p, NAME));
        if (required.isEmpty() ||
            optional.stream().anyMatch(required::contains) ||
            (backup.archive() == null) == (backup.pointer() == null)) throw invalid();
        if (backup.archive() != null) {
            if (!matches(backup.archive(), NAME) ||
                !backup.archive().endsWith(".tar") ||
                backup.pointerField() != null ||
                backup.parent() != null) throw invalid();
        } else if (!backup
                .pointer()
                .matches("\\.?[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}") ||
            backup.pointer().startsWith(".sspks-") ||
            (backup.parent() != null && !matches(backup.parent(), NAME)) ||
            (backup.pointerField() != null &&
                !matches(backup.pointerField(), FIELD))) {
            throw invalid();
        }
    }
}
