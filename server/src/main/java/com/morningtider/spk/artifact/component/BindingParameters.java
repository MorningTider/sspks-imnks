package com.morningtider.spk.artifact.component;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * 从受信验收定义派生可编辑字段。只投影已有的标量，未知协议保持原样。
 */
public final class BindingParameters {

    /**
     * 可编辑参数在表单中的定位、分组、数据类型和整数边界。
     */
    public record Field(String path,
        String label,
        String group,
        String type,
        Long minimum,
        Long maximum) {}

    private static final String PATH = "[A-Za-z0-9_][A-Za-z0-9_.-]*";
    private static final Pattern RELATIVE = Pattern.compile(PATH + "(?:/" + PATH + ")*");
    private static final Pattern DEPENDENCY = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}>=[0-9]{1,9}(?:\\.[0-9]{1,9}){0,3}(?:-[0-9]{1,9})?");
    private static final String HTTP = "HTTP 探测";
    private static final String STORAGE = "工作目录与备份";
    private static final String DATABASE = "PostgreSQL";
    private static final String MIGRATION = "迁移与升级";

    private record Parameter(Field field,
        JsonNode initial,
        Predicate<JsonNode> allowed) {}

    private final ObjectNode original;
    private final List<Parameter> parameters = new ArrayList<>();

    private BindingParameters(ObjectNode definition) {
        require(definition != null && definition.path("profile").isObject());
        original = definition;
        if (definition.has("contract")) migration(definition.path("contract"));
        else application(definition.path("profile"));
    }

    private void application(JsonNode profile) {
        if (!profile.has("phasePorts")) number("/profile/http/port",
            "服务端口",
            HTTP,
            1,
            65535);
        number("/profile/http/timeout", "请求超时（秒）", HTTP, 1, 60);
        number("/profile/curl/timeout", "就绪检查超时（秒）", HTTP, 1, 60);
        text("/profile/curl/path",
            "就绪检查路径",
            HTTP,
            BindingParameters::endpoint);
        text("/profile/http/prefix",
            "接口路径前缀",
            HTTP,
            value ->
                value.equals("/") ||
                (value.length() > 2 &&
                    value.endsWith("/") &&
                    endpoint(value.substring(0, value.length() - 1))));
        profile
            .path("http")
            .path("groups")
            .properties()
            .forEach(group -> steps(group.getKey(), group.getValue()));
        directory("/profile/marker/payload", "安装包插件标记", STORAGE);
        directory("/profile/marker/backup", "备份插件标记", STORAGE);
        directory("/profile/backup/archive", "备份归档", STORAGE);
        paths("/profile/backup/directories",
            "备份目录",
            STORAGE,
            BindingParameters::relative);
        alias(profile.path("aliases"),
            "python",
            "Python",
            "python(?:3(?:\\.[0-9]+)?)?");
        alias(profile.path("aliases"), "node", "Node.js", "node");
        JsonNode postgres = profile.path("postgres");
        int lowest = postgres.has("ioMethod")
            ? 18
            : "builtin".equals(postgres.path("localeProvider").asText())
              ? 17
              : 10;
        number("/profile/postgres/major", "数据库主版本", DATABASE, lowest, 99);
        directory("/profile/postgres/directory", "运行时目录", DATABASE);
        directory("/profile/postgres/bin", "程序目录", DATABASE);
        directory("/profile/postgres/share", "共享目录", DATABASE);
        directory("/profile/postgres/libs", "动态库目录", DATABASE);
        paths("/profile/postgres/extensions", "扩展", DATABASE, value ->
            value.matches("[a-z_][a-z_0-9-]{0,62}"));
    }

    /**
     * 列出该定义已有的可编辑项。
     *
     * @param definition 受信定义
     * @return 按展示顺序排列的字段
     */
    public static List<Field> fields(ObjectNode definition) {
        return new BindingParameters(definition).parameters
            .stream()
            .map(Parameter::field)
            .toList();
    }

    /**
     * 只返回允许进入管理表单的当前值。
     *
     * @param definition 受信定义
     * @return 以字段指针为键的平铺标量
     */
    public static ObjectNode values(ObjectNode definition) {
        BindingParameters form = new BindingParameters(definition);
        ObjectNode result = definition.objectNode();
        for (Parameter parameter : form.parameters)
            result.set(parameter.field.path, parameter.initial);
        return result;
    }

    /**
     * 核对完整字段集，将参数应用于受信定义的独立副本。
     *
     * @param definition 受信定义
     * @param values 已批准的完整表单
     * @return 合并后的定义
     * @throws IllegalArgumentException 参数缺失、越界、相互冲突或超出可编辑范围
     */
    public static ObjectNode apply(ObjectNode definition, JsonNode values) {
        BindingParameters form = new BindingParameters(definition);
        require(values != null &&
                values.isObject() &&
                values.size() == form.parameters.size());
        ObjectNode result = definition.deepCopy();
        for (Parameter parameter : form.parameters) {
            String path = parameter.field.path;
            JsonNode value = values.path(path);
            require(parameter.allowed.test(value));
            if (parameter.initial.equals(value)) continue;
            JsonPointer pointer = JsonPointer.compile(path);
            JsonNode parent = result.at(pointer.head());
            String name = pointer.last().getMatchingProperty();
            if (path.startsWith("/profile/aliases/")) {
                // 受信定义中的路径是键，表单只按工具标识暴露唯一的路径值。
                ObjectNode aliases = (ObjectNode) parent;
                require(!aliases.has(value.textValue()));
                aliases.remove(parameter.initial.textValue());
                aliases.put(value.textValue(), name);
            } else if (parent.isArray()) {
                ((ArrayNode) parent).set(pointer.last().getMatchingIndex(),
                    value);
            } else {
                ((ObjectNode) parent).set(name, value);
            }
        }
        if (result.has("contract")) validateLayout(result.path("contract"));
        else {
            distinct(result.at("/profile/backup/directories"));
            distinct(result.at("/profile/postgres/extensions"));
        }
        return result;
    }

    private void steps(String group, JsonNode steps) {
        if (!group.matches("[A-Za-z0-9_-]{1,64}") || !steps.isArray()) return;
        for (int i = 0; i < steps.size(); i++) {
            JsonNode step = steps.get(i);
            if (!step.has("path")) continue;
            String base = "/profile/http/groups/" + group + "/" + i + "/";
            String label = group + " 第 " + (i + 1) + " 步";
            number(base + "attempts", label + "尝试次数", HTTP, 1, 120);
            number(base + "port", label + "端口", HTTP, 1, 65535);
            // 模板、查询字符串及带有特殊字符的请求路径均留在受信定义内。
            text(base + "path",
                label + "路径",
                HTTP,
                step.path("path").asText().startsWith("/")
                    ? BindingParameters::endpoint
                    : BindingParameters::relative);
        }
    }

    private void alias(JsonNode aliases,
        String command,
        String label,
        String binary) {
        List<String> paths = aliases
            .properties()
            .stream()
            .filter(entry -> command.equals(entry.getValue().textValue()))
            .map(entry -> entry.getKey())
            .toList();
        if (paths.size() != 1) return;
        Pattern format = Pattern.compile(PATH + "/target/(?:[^/]+/)*" + binary);
        add(new Field("/profile/aliases/" + command,
                label + " 运行时别名",
                "运行时",
                "string",
                null,
                null),
            TextNode.valueOf(paths.getFirst()),
            value ->
                value.isTextual() &&
                relative(value.textValue()) &&
                format.matcher(value.textValue()).matches());
    }

    private void migration(JsonNode contract) {
        require(contract.isObject());
        directory("/profile/sourceArchive", "源码归档", MIGRATION);
        directory("/profile/sourceRecord", "源码构建记录", MIGRATION);
        directory("/profile/sourceTools", "源码工具目录", MIGRATION);
        directory("/profile/sourceHooks", "源码钩子目录", MIGRATION);
        directory("/profile/sourceMigrations", "源码迁移目录", MIGRATION);
        directory("/profile/workingDirectory", "应用工作目录", MIGRATION);
        directory("/profile/storage", "应用数据目录", MIGRATION);
        directory("/contract/migrations", "制品迁移目录", MIGRATION);
        directory("/contract/metadata", "验收元数据", MIGRATION);
        directory("/contract/receipt", "验收回执", MIGRATION);
        directory("/contract/inventory", "制品清单", MIGRATION);
        String dependency = contract.path("dependency").asText();
        int boundary = dependency.indexOf(">=");
        if (boundary > 0) text("/contract/dependency",
            "运行依赖最低版本",
            MIGRATION,
            value ->
                DEPENDENCY.matcher(value).matches() &&
                value.startsWith(dependency.substring(0, boundary + 2)));
    }

    private void paths(String path,
        String label,
        String group,
        Predicate<String> valid) {
        JsonNode array = original.at(path);
        if (!array.isArray()) return;
        for (int i = 0; i < array.size(); i++) text(path + "/" + i,
            label + " " + (i + 1),
            group,
            valid);
    }

    private void directory(String path, String label, String group) {
        text(path, label, group, BindingParameters::relative);
    }

    private void text(String path,
        String label,
        String group,
        Predicate<String> valid) {
        add(new Field(path, label, group, "string", null, null),
            original.at(path),
            node -> node.isTextual() && valid.test(node.textValue()));
    }

    private void number(String path,
        String label,
        String group,
        long minimum,
        long maximum) {
        add(new Field(path, label, group, "integer", minimum, maximum),
            original.at(path),
            node ->
                node.isIntegralNumber() &&
                node.canConvertToLong() &&
                node.longValue() >= minimum &&
                node.longValue() <= maximum);
    }

    private void add(Field field,
        JsonNode initial,
        Predicate<JsonNode> allowed) {
        if (allowed.test(initial)) parameters.add(new Parameter(field, initial, allowed));
    }

    private static boolean relative(String value) {
        return value.length() <= 256 && RELATIVE.matcher(value).matches();
    }

    private static boolean endpoint(String value) {
        return value.startsWith("/") && relative(value.substring(1));
    }

    private static void distinct(JsonNode array) {
        if (!array.isArray()) return;
        HashSet<JsonNode> unique = new HashSet<>();
        for (JsonNode value : array) require(unique.add(value));
    }

    private static void validateLayout(JsonNode contract) {
        List<String> paths = new ArrayList<>();
        for (String key : List.of("migrations",
            "metadata",
            "receipt",
            "inventory",
            "policy")) {
            if (!contract.has(key)) continue;
            String path = contract.path(key).asText();
            for (String previous : paths)
                require(!previous.equals(path) &&
                        !previous.startsWith(path + "/") &&
                        !path.startsWith(previous + "/"));
            paths.add(path);
        }
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("验收绑定参数与受信定义不符");
    }
}
