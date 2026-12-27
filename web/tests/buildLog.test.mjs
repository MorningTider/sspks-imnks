import assert from "node:assert/strict";
import { test } from "node:test";
import {
    indexBuildLog,
    nextLogError,
    combineSourceFailures,
    phaseOutput,
    stageRange,
} from "../src/utils/buildLog.ts";

test("跳过超时配置，先定位 Git 的非零退出行", () => {
    const { errors } = indexBuildLog(
        [
            "Git HTTPS: private transport, timeout 600s, up to 3 attempts.",
            "构建超时 3600 秒，exit 0",
            "Git HTTPS 1/3: fetch-source (exit 128).",
            "stage=fetch-source failed (CalledProcessError)",
            "Connection timed out after 10 seconds",
            "Connection timeout",
            "exit status 1",
        ].join("\n"),
        "",
    );
    assert.deepEqual(errors, [2, 3, 4, 5, 6]);
});

test("忽略构建指令中的报错处理和静态资源文件名，保留实际输出", () => {
    const text = [
        '#15 [backend  5/14] RUN echo "Temporary transfer failure" || exit 1',
        "#14 588.0 dist/assets/RemoteComponentError.vue_vue_type_script.js",
        "#30 ERROR: process did not complete successfully: exit code: 1",
        "#15 78.0 Temporary transfer failure",
        "module.NotFoundError: missing input",
    ].join("\n");
    assert.deepEqual(indexBuildLog(text, "").errors, [2, 3, 4]);
    assert.deepEqual(indexBuildLog(text, "failure").errors, [1]);
});

test("过滤保留空行、行号与字面量匹配", () => {
    const data = indexBuildLog(
        "start\r\n\r\n[A] fatal: denied\r\nok [a]\r\n",
        "[a]",
    );
    assert.deepEqual(data.matches, [2, 3]);
    assert.equal(data.lines[1], "");
    assert.deepEqual(data.errors, [0]);
    assert.equal(nextLogError([], undefined, 1), undefined);
});
test("搜索上下文限制在原文范围内，合并相邻命中，保留原始行号和实际匹配数", () => {
    const text = "hit\nabc\nhit\nerror\n4\n5\n6\n7\n8\n9\n10\nhit";
    const result = indexBuildLog(text, "hit", true);
    assert.deepEqual(result.matches, [0, 1, 2, 3, 4, 5, 8, 9, 10, 11]);
    assert.equal(result.count, 3);
    assert.deepEqual(result.errors, [3]);
    assert.equal(indexBuildLog(text, "missing", true).matches.length, 0);
    assert.equal(indexBuildLog(text, "", true).matches.length, 12);
});

test("跨页定位异常并循环，不漏掉首行", () => {
    const text = [
        "ERROR test",
        ...Array(200).fill("ok"),
        "ValueError: bad value",
        "启动失败",
    ].join("\n");
    const { errors } = indexBuildLog(text, "");
    assert.deepEqual(errors, [0, 201, 202]);
    assert.equal(nextLogError(errors, undefined, 1), 0);
    assert.equal(nextLogError(errors, 0, -1), 202);
    assert.equal(nextLogError(errors, 0, 1), 201);
    assert.equal(nextLogError(errors, 202, 1), 0);
});

test("旧 Worker 将拉取失败拆成两段，按同次尝试合并耗时、日志和错误位置", () => {
    const fetch = {
        attemptId: "a",
        position: 2,
        stage: "fetch-source",
        state: "SUCCEEDED",
        durationMillis: 595000,
    };
    for (const stage of ["source-auth", "source-transient"]) {
        const failure = {
            attemptId: "a",
            position: 3,
            stage,
            state: "FAILED",
            durationMillis: 1,
        };
        const combined = combineSourceFailures([fetch, failure]);
        assert.deepEqual(combined, [
            { ...failure, position: 2, durationMillis: 595001 },
        ]);
        assert.deepEqual(combineSourceFailures([failure]), [failure]);
        assert.equal(
            combineSourceFailures([fetch, { ...failure, attemptId: "b" }])
                .length,
            2,
        );
        const lines = [
            "--- claimed ---",
            "--- fetch-source ---",
            "fatal: disconnect",
            "--- " + stage + " ---",
            "stage=" + stage + " failed",
            "--- cleanup ---",
        ];
        assert.deepEqual(stageRange(lines, stage), [1, 5]);
        assert.deepEqual(stageRange(lines.slice(0, 3), stage), [1, 3]);
        const indexed = indexBuildLog(lines.join("\n"), "", false, stage);
        assert.deepEqual(
            indexed.errors.map((index) => indexed.matches[index]),
            [2, 4],
        );
        assert.equal(
            phaseOutput(
                { "fetch-source": "fatal: disconnect", [stage]: "failed" },
                stage,
            ),
            "fatal: disconnect\nfailed",
        );
    }
});
