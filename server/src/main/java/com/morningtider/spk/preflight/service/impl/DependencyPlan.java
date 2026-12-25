package com.morningtider.spk.preflight.service.impl;

import com.morningtider.spk.preflight.dto.DependencyAvailabilityDto.Item;
import com.morningtider.spk.preflight.service.impl.DependencyCatalog.Candidate;
import com.morningtider.spk.preflight.service.impl.DependencyCatalog.Declarations;
import com.morningtider.spk.preflight.service.impl.DependencyCatalog.Offers;
import com.morningtider.spk.preflight.service.impl.PackageRequirements.Rule;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 对多个上游共用的同名依赖只选一个版本。后续约束收紧时回溯其他可见来源。
 */
final class DependencyPlan {

    private static final int MAX_ROWS = 128;
    private static final int MAX_ATTEMPTS = 256;
    private static final Offers EMPTY = new Offers(null,
        null,
        null,
        null,
        null,
        false,
        List.of());
    private final String root;
    private final String version;
    private final Declarations declarations;
    private final DependencyCatalog catalog;
    private final Map<String, Candidate> choices = new HashMap<>();
    private int attempts;

    DependencyPlan(String root,
        String version,
        Declarations declarations,
        DependencyCatalog catalog) {
        this.root = root;
        this.version = version;
        this.declarations = declarations;
        this.catalog = catalog;
    }

    record Result(boolean allowed,
        List<Item> items,
        List<String> order,
        List<String> warnings) {}

    Result resolve() {
        Attempt plan = new Attempt();
        plan.walk(root, declarations);
        if (++attempts >= MAX_ATTEMPTS && !plan.pending.isEmpty()) {
            plan.problem(root, root, "候选组合过多，未能核实所有约束");
            return plan.report();
        }
        if (plan.pending.isEmpty()) return plan.report();
        String id = plan.pending.keySet().iterator().next();
        List<Rule> constraints = plan.pending.get(id);
        Offers offers = catalog.required(id, constraints);
        Result first = null;
        try {
            for (Candidate option : offers.choices()) {
                if (!constraints
                        .stream()
                        .allMatch(rule -> offers.acceptable(option, rule))) continue;
                choices.put(id, option);
                Result result = resolve();
                if (result.allowed()) return result;
                if (first == null) first = result;
                if (attempts >= MAX_ATTEMPTS) break;
            }
            if (first != null) return first;
            // 缺项也继续列出其他可达依赖，便于一次处理多项问题。
            choices.put(id, null);
            return resolve();
        } finally {
            choices.remove(id);
        }
    }

    private final class Attempt {

        private final Map<String, List<Rule>> pending = new LinkedHashMap<>();
        private final List<Item> rows = new ArrayList<>();
        private final Set<String> warnings = new LinkedHashSet<>();
        private final List<String> order = new ArrayList<>();
        private final Set<String> stack = new LinkedHashSet<>();
        private final Set<String> visited = new HashSet<>();
        private int edges;

        private Result report() {
            boolean allowed = rows
                .stream()
                .noneMatch(row -> "BLOCKED".equals(row.verdict()));
            return new Result(allowed,
                List.copyOf(rows),
                allowed ? List.copyOf(order) : List.of(),
                List.copyOf(warnings));
        }

        private void walk(String id, Declarations node) {
            stack.add(id);
            String path = String.join(" → ", stack);
            if (node.problem() != null) problem(id, path, node.problem());
            if (node.warning() != null) warnings.add(id + " " + node.warning());
            for (Rule rule : node.required()) {
                if (++edges > MAX_ROWS) {
                    if (edges == MAX_ROWS + 1) problem(id,
                        path,
                        "超过 128 条必需依赖和冲突的检查上限");
                    break;
                }
                String line = path + " → " + rule.id();
                if (rule.conflict()) checkConflict(rule, line);
                else checkRequired(rule, line);
            }
            for (Rule rule : node.recommended()) {
                if (rows.size() >= MAX_ROWS) {
                    warnings.add("推荐依赖超出显示上限，部分提醒已省略。");
                    break;
                }
                Offers available = catalog.offers(rule.id());
                Candidate preferred = choices.containsKey(rule.id())
                    ? choices.get(rule.id())
                    : available
                          .choices()
                          .stream()
                          .filter(option -> available.acceptable(option, rule))
                          .findFirst()
                          .orElse(null);
                boolean satisfies =
                    preferred != null && available.acceptable(preferred, rule);
                rows.add(row(rule.id(),
                        path + " → " + rule.id(),
                        "推荐 " + rule.expression(),
                        "RECOMMENDED",
                        available,
                        satisfies ? preferred : null,
                        satisfies ? "PASS" : "WARNING",
                        satisfies
                            ? "推荐版本可用，不自动安装"
                            : "未满足推荐版本，不阻止发布"));
            }
            stack.remove(id);
        }

        private void checkConflict(Rule rule, String path) {
            String id = rule.id();
            Candidate planned = choices.get(id);
            Offers available = catalog.offers(id);
            String current = available.installed();
            String next = id.equals(root)
                ? version
                : planned == null
                  ? null
                  : planned.version();
            boolean blocked =
                available.stale() ||
                conflicts(rule, current) ||
                conflicts(rule, next);
            rows.add(row(id,
                    path,
                    rule.description(),
                    "CONFLICT",
                    available,
                    planned,
                    blocked ? "BLOCKED" : "PASS",
                    available.stale()
                        ? "需要重新同步设备清单以核实冲突"
                        : blocked
                          ? "已安装或计划安装的版本与声明冲突，或版本无法比较"
                          : "当前范围未发现冲突"));
        }

        private boolean conflicts(Rule rule, String value) {
            return (value != null &&
                (!PackageRequirements.numeric(value) || rule.matches(value)));
        }

        private void checkRequired(Rule rule, String path) {
            String id = rule.id();
            if (stack.contains(id)) {
                problem(id, path, "循环依赖");
                return;
            }
            if (stack.size() >= 12) {
                problem(id, path, "超过 12 层依赖的检查上限");
                return;
            }
            if (!choices.containsKey(id)) {
                pending
                    .computeIfAbsent(id, ignored -> new ArrayList<>())
                    .add(rule);
                return;
            }
            Candidate choice = choices.get(id);
            Offers available = catalog.offers(id);
            boolean matches =
                choice != null && available.acceptable(choice, rule);
            String reason =
                choice == null
                    ? catalog.missing(id)
                    : !matches
                      ? "与其他依赖路径的版本要求冲突"
                      : choice.installed()
                        ? "目标设备已安装"
                        : available.installed() == null
                          ? "需先安装"
                          : "需先更新";
            rows.add(row(id,
                    path,
                    rule.description(),
                    "REQUIRED",
                    available,
                    choice,
                    matches ? "PASS" : "BLOCKED",
                    reason));
            if (!matches || !visited.add(id)) return;
            if (choice.installed() && choice.file() == null) {
                warnings.add(id + " 已安装，无同版本本地 SPK，无法展开其内部依赖。");
            }
            if ("SYNOLOGY".equals(choice.source())) {
                warnings.add("群晖官方依赖已核对机型、DSM 和下载响应，安装时由 DSM 获取。目录未披露的下级依赖仍需实机确认。");
            } else if (choice.external() != null) {
                warnings.add("第三方依赖仅核对实时目录及其公开声明，未下载或执行外部 SPK。");
            }
            walk(id, catalog.expand(choice));
            if (!choice.installed()) order.add(id + " " + choice.version());
        }

        private void problem(String id, String path, String reason) {
            rows.add(row(id,
                    path,
                    "完整可核实的依赖声明",
                    "REQUIRED",
                    EMPTY,
                    null,
                    "BLOCKED",
                    reason));
        }
    }

    private static Item row(String id,
        String path,
        String requirement,
        String kind,
        Offers available,
        Candidate selected,
        String verdict,
        String reason) {
        return new Item(id,
            path,
            requirement,
            kind,
            available.installed(),
            available.stable(),
            available.channel(),
            available.pin(),
            available.external() == null ? null : available.external().source(),
            available.external() == null
                ? null
                : available.external().version(),
            selected == null ? null : selected.source(),
            selected == null ? null : selected.version(),
            selected == null || selected.file() == null
                ? null
                : selected.file().getId(),
            verdict,
            reason);
    }
}
