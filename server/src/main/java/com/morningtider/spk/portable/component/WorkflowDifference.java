package com.morningtider.spk.portable.component;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.portable.dto.TransferDto.Change;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 在规范化配置上比较字段，不回显旧值或新值。
 * 对象按键名排序，数组按位置比较，整项新增或删除时记录父路径。
 */
public final class WorkflowDifference {

    private static final int LIMIT = 100;
    private final List<Change> changes = new ArrayList<>();
    private int total;

    private WorkflowDifference() {}

    /**
     * 变更总数和最多一百个可展示的 JSON Pointer。
     */
    public record Summary(int count, List<Change> changes) {}

    /**
     * 列出变更位置。
     *
     * @param before 原配置，尚无已保存流程时可为空
     * @param after 待导入的配置
     * @return 最多一百个字段变化
     */
    public static List<Change> compare(JsonNode before, JsonNode after) {
        return summarize(before, after).changes();
    }

    /**
     * 比较两个文档并统计包括截断项在内的变化数量。
     *
     * @param before 原配置，尚无已保存流程时可为空
     * @param after 待导入的配置
     * @return 变化数量和位置
     */
    public static Summary summarize(JsonNode before, JsonNode after) {
        WorkflowDifference result = new WorkflowDifference();
        result.walk("", before, after);
        return new Summary(result.total, List.copyOf(result.changes));
    }

    private void walk(String path, JsonNode before, JsonNode after) {
        if (before == after) return;
        if (before == null || after == null) {
            add(path, before == null ? "ADDED" : "REMOVED");
        } else if (before.isObject() && after.isObject()) {
            Set<String> keys = new TreeSet<>();
            before.fieldNames().forEachRemaining(keys::add);
            after.fieldNames().forEachRemaining(keys::add);
            for (String key : keys) {
                String token = key.replace("~", "~0").replace("/", "~1");
                walk(path + "/" + token, before.get(key), after.get(key));
            }
        } else if (before.isArray() && after.isArray()) {
            for (int index = 0;
                index < Math.max(before.size(), after.size());
                index++) {
                walk(path + "/" + index, before.get(index), after.get(index));
            }
        } else if (!before.equals(after)) {
            add(path, "CHANGED");
        }
    }

    private void add(String path, String kind) {
        total++;
        if (changes.size() < LIMIT) changes.add(new Change(path, kind));
    }
}
