package com.morningtider.spk.build.service.impl;

import com.morningtider.spk.build.dto.BuildAttemptPhaseDetailDto;
import com.morningtider.spk.build.dto.BuildClaimTimingDto;
import com.morningtider.spk.build.dto.BuildTestReportDto;
import com.morningtider.spk.build.dto.BuildTestReportDto.Result;
import com.morningtider.spk.build.entity.BuildTaskDo;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** 将锁定修订的测试阶段与 Worker 记录一一对照，同一任务的不同尝试不混用。 */
final class BuildProjectTests {

    private BuildProjectTests() {}

    static BuildTestReportDto report(BuildTaskDo task,
        List<String> tests,
        boolean packageOnly,
        String phase,
        BuildClaimTimingDto claim,
        List<BuildAttemptPhaseDetailDto> history,
        List<String> order) {
        if (packageOnly) return new BuildTestReportDto(List.of(),
            null,
            new Result("SKIPPED", 0, "已跳过（复用应用归档）"),
            Map.of());
        if (tests.isEmpty()) return new BuildTestReportDto(tests,
            null,
            new Result("NOT_CONFIGURED", 0, "未配置"),
            Map.of());

        Map<String, Result> attempts = new LinkedHashMap<>();
        history
            .stream()
            .collect(Collectors.groupingBy(BuildAttemptPhaseDetailDto::attemptId))
            .forEach((key, rows) ->
                attempts.put(key, completed(tests, rows, order)));
        // 较早的 Worker 可能没有回传时间线。不能把重试前的旧结果算作本次结果。
        String currentId = null;
        if (!history.isEmpty() &&
            ("SUCCEEDED".equals(task.getState()) ||
                "FAILED".equals(task.getState()))) {
            BuildAttemptPhaseDetailDto first = history.getFirst();
            boolean failed = history
                .stream()
                .anyMatch(row ->
                        first.attemptId().equals(row.attemptId()) &&
                        "FAILED".equals(row.state()));
            if (failed == "FAILED".equals(task.getState()) &&
                (claim == null ||
                    Instant.parse(first.finishedAt()).toEpochMilli() >=
                        claim.claimedAt())) {
                currentId = first.attemptId();
            }
        }
        Result current = switch (task.getState()) {
            case "QUEUED" -> new Result("PENDING", 0, "等待执行");
            case "RUNNING", "CANCELLING" -> phase != null &&
            tests.contains(phase)
                ? new Result("RUNNING", 0, "执行中")
                : new Result("PENDING", 0, "等待结果");
            case "TIMED_OUT", "CANCELLED" -> task.getLeaseId() == null
                ? new Result("SKIPPED", 0, "已跳过")
                : unknown(0);
            default -> currentId == null ? unknown(0) : attempts.get(currentId);
        };
        return new BuildTestReportDto(tests, currentId, current, attempts);
    }

    private static Result completed(List<String> tests,
        List<BuildAttemptPhaseDetailDto> rows,
        List<String> order) {
        Set<String> successes = new HashSet<>();
        boolean failed = false;
        for (BuildAttemptPhaseDetailDto row : rows) {
            if (!tests.contains(row.stage())) continue;
            if ("FAILED".equals(row.state())) failed = true;
            if ("SUCCEEDED".equals(row.state())) successes.add(row.stage());
        }
        int passed = successes.size();
        if (failed) return new Result("FAILED", passed, "失败");
        if (passed == tests.size()) return new Result("PASSED", passed, "通过");
        // 若任务在较早阶段终止，后续测试未执行。未上报必经阶段时仍保留“未确认”。
        BuildAttemptPhaseDetailDto last = rows.getLast();
        int position = order.indexOf(last.stage());
        if ("FAILED".equals(last.state()) &&
            position >= 0 &&
            tests
                .stream()
                .filter(stage -> !successes.contains(stage))
                .allMatch(stage -> order.indexOf(stage) > position)) {
            return new Result("SKIPPED", passed, "已跳过");
        }
        return unknown(passed);
    }

    private static Result unknown(int passed) {
        return new Result("UNCONFIRMED", passed, "未确认");
    }
}
