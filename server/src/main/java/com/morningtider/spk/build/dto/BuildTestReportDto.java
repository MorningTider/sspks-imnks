package com.morningtider.spk.build.dto;

import java.util.List;
import java.util.Map;

/**
 * 按任务锁定的配方修订和各次尝试的执行证据分别展示项目测试。
 * 不从构建结局或日志文本推测测试结果。
 */
public record BuildTestReportDto(List<String> stages,
    String currentAttemptId,
    Result current,
    Map<String, Result> attempts) {
    /** 单次尝试中已确认通过的测试步骤数与结论。 */
    public record Result(String status, int passed, String label) {}
}
