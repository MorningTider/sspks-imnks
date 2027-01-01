import assert from "node:assert/strict";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { h } from "vue";
import { renderToString } from "vue/server-renderer";
import { phaseLabel } from "../src/utils/buildDisplay.ts";
import {
    indexBuildLog,
    nextLogError,
    combineSourceFailures,
    phaseOutput,
    stageRange,
    logLevel,
    diagnoseLog,
    preferredLogError,
} from "../src/utils/buildLog.ts";

test("仅内置自动验证任务在校验阶段显示隔离运行", () => {
    const task = {image: "auto-verify"};
    assert.equal(phaseLabel("validate-spk", task), "隔离运行包内应用");
    assert.equal(phaseLabel("custom-stage-1", task), "编译构建");
    assert.equal(phaseLabel("validate-spk"), "静态校验 SPK");
    assert.equal(phaseLabel("custom-stage-1", {image: "other"}), "构建步骤 1");
});

test("容器内存超限只接受宿主上报的资源阶段和判定记录", () => {
    const lines = [
        "exit 137 OOMKilled=false",
        "Build example stage=resource-exhausted failed (CalledProcessError)",
        "[worker-cause] container-oom",
    ];
    assert.equal(
        diagnoseLog(lines, 0, 3, "resource-exhausted")?.category,
        "构建容器内存超限",
    );
    assert.equal(diagnoseLog(lines, 0, 3, "custom-stage-1"), undefined);
    lines[2] = "[worker-cause] docker-disk-full";
    assert.equal(
        diagnoseLog(lines, 0, 3, "resource-exhausted")?.category,
        "Docker 存储空间不足",
    );
    assert.equal(diagnoseLog(lines, 0, 1, "resource-exhausted"), undefined);
});

test("区分授权快照错误、真实编译失败和构建资源不足", () => {
    for (const [line, category] of [
        ["[worker-cause] network-policy", "网络配置校验失败"],
        ["[worker-cause] dependency-policy", "依赖源配置校验失败"],
        ["[worker-cause] acceptance-policy", "验收配置校验失败"],
        [
            "worker failed - 无法核验平台验收参数，请检查 Worker 基线和审批修订。",
            "验收配置校验失败",
        ],
        ["app.cs(10,5): error CS0103: name unavailable", "编译错误"],
        ["error[E0308]: mismatched types", "编译错误"],
        ["src/main.ts(10,5): error TS2304: missing type", "编译错误"],
        ["main.go:12:6: undefined: pkg", "编译错误"],
        ["[worker-cause] disk-full", "磁盘不足"],
        ["./build: gcc: command not found", "构建工具缺失"],
        [
            "app.cpp:8:5: fatal error: ssl.h: No such file or directory",
            "系统库或头文件缺失",
        ],
        ["ModuleNotFoundError: No module named 'example'", "项目依赖缺失"],
        ["package requires a different Python", "构建工具版本不兼容"],
        ["Environment download: NO_MATCH", "没有匹配的可信工具版本"],
    ])
        assert.equal(diagnoseLog([line], 0, 1)?.category, category, line);
});

test("CMake 可选能力探测仅作为信息，保留真正的配置和编译错误", () => {
    for (const line of [
        "-- Performing Test HAVE_NDIR_H - Failed",
        "#23 12.37 -- Performing Test CMAKE_HAVE_LIBC_PTHREAD - Failed",
        " 1.190 -- Performing Test HAVE_TIMEOUT - Failed",
        "-- Check size of __int64 - failed",
        "-- Looking for ENOTFOUND - not found",
    ]) {
        assert.equal(logLevel(line), "info", line);
        assert.equal(diagnoseLog([line], 0, 1), undefined);
    }
    for (const line of [
        "CMake Error at CMakeLists.txt:15 (message):",
        "#8 2.7 -- Configuring incomplete, errors occurred!",
        "-- Performing Test HAVE_OPTION - Failed: fatal error",
        "src/test.c:42:5: error: unknown type name",
        "1/1 Test #1: integration ............***Failed",
    ])
        assert.equal(logLevel(line), "error", line);
});

test("资源清单和 APT 警告不干扰后续异常定位，真正的权限错误保留", () => {
    const lines = [
        "#13 25.11 dist/assets/usePermissions-DtUgnP9I.js  0.46 kB │ gzip:  0.28 kB",
        "#13 25.11 dist/assets/source-errors-BZgLRUxb.js  0.67 kB │ gzip:  0.39 kB",
        "assets/timeout.css  1.23 kB",
        "#9 27.91 W: Download is performed unsandboxed as root - pkgAcquire::Run (13: Permission denied)",
        "Traceback (most recent call last):",
        "TimeoutError: The read operation timed out",
    ];
    const data = indexBuildLog(lines.join("\n"), "");
    assert.deepEqual(data.warnings, [3]);
    assert.deepEqual(data.errors, [4, 5]);
    assert.equal(preferredLogError(data), 5);
    assert.equal(diagnoseLog(lines, 0, lines.length).line, 5);
    assert.equal(diagnoseLog(["usePermissions"], 0, 1), undefined);
    for (const message of [
        "#11 3.51 E: permission denied",
        "error: EPERM opening dist/assets/errors.js",
        "dist/assets/errors.js: EACCES",
    ]) {
        assert.equal(logLevel(message), "error");
        assert.equal(diagnoseLog([message], 0, 1).category, "文件权限");
    }
});

test("按失败阶段和原始行号定位 Python 网络异常，跳过回溯头和退出汇总", () => {
    for (const failure of [
        "TimeoutError: The read operation timed out",
        "urllib.error.URLError: <urlopen error [SSL: UNEXPECTED_EOF_WHILE_READING] EOF occurred in violation of protocol (_ssl.c:1011)>",
    ]) {
        const lines = [
            "--- fetch-source ---",
            "fatal: earlier retry",
            "--- custom-stage-1 ---",
            ...Array(1141).fill(
                "#20 1.8 -- Performing Test HAVE_NDIR_H - Failed",
            ),
            "Traceback (most recent call last):",
            "    urllib.request.urlopen(url, timeout=60)",
            "    return opener.open(url, data, timeout)",
            failure,
            "Build container failed: false 1 (docker start: 1).",
            "Build abc stage=custom-stage-1 failed (CalledProcessError)",
        ];
        const [start, end] = stageRange(lines, "custom-stage-1");
        const diagnosis = diagnoseLog(lines, start, end);
        assert.equal(diagnosis.category, "网络连接");
        assert.equal(diagnosis.line + 1, 1148);
        for (const phase of ["", "custom-stage-1"]) {
            const data = indexBuildLog(lines.join("\n"), "", false, phase);
            const chosen = preferredLogError(data, { start, end });
            assert.equal(data.matches[chosen] + 1, 1148);
            assert.ok(data.errors.includes(chosen));
            assert.equal(data.matches[data.errors.at(-1)], lines.length - 1);
        }
    }
});

test("BuildKit 和 Worker 退出汇总只作后备定位，命令内的报错处理不参与诊断", () => {
    const summaries = [
        '#13 ERROR: process "/bin/sh -c echo EACCES" did not complete successfully: exit code: 1',
        "ERROR: failed to build: failed to solve: process did not complete successfully: exit code: 1",
        "Build container failed: false 1 (docker start: 1).",
        "Build abc stage=custom-stage-1 failed (CalledProcessError)",
    ];
    assert.equal(diagnoseLog(summaries, 0, summaries.length), undefined);
    for (const summary of summaries) {
        assert.equal(preferredLogError(indexBuildLog(summary, "")), 0);
        const data = indexBuildLog(
            [
                summary,
                " > [app 1/3] RUN echo failed",
                "CMake Error: missing input",
            ].join("\n"),
            "",
        );
        assert.deepEqual(data.errors, [0, 2]);
        assert.equal(preferredLogError(data), 2);
    }
    assert.equal(preferredLogError(indexBuildLog("ok", "")), undefined);
});

test("阶段预览与带行号日志都不标红探测，截断预览和归档分别定位同一故障", async (t) => {
    const vite = await createServer({
        root: fileURLToPath(new URL("../", import.meta.url)),
        server: { middlewareMode: true, hmr: false, watch: null, ws: false },
        optimizeDeps: { noDiscovery: true },
    });
    t.after(() => vite.close());
    const { default: Code } = await vite.ssrLoadModule(
        "/src/components/TraceCode.vue",
    );
    const { default: Monitor } = await vite.ssrLoadModule(
        "/src/components/WorkflowBuildMonitor.vue",
    );
    const probe = "-- Performing Test HAVE_NDIR_H - Failed";
    for (const lineNumbers of [undefined, [1]]) {
        const html = await renderToString(
            h(Code, { text: probe, label: "阶段日志", lineNumbers }),
        );
        assert.ok(html.includes(probe));
        assert.doesNotMatch(html, /token-error|data-level="error"/);
    }
    const tail = [
        ...Array(1145).fill(probe),
        "Traceback (most recent call last):",
        "TimeoutError: The read operation timed out",
        "Build container failed: false 1 (docker start: 1).",
        "Build abc stage=custom-stage-1 failed (CalledProcessError)",
    ];
    const output = ["[Earlier build output omitted]", ...tail].join("\n");
    const archive = [
        "--- custom-stage-1 ---",
        // 下载进度用回车覆盖同一行，工作台只为 LF 和 CRLF 增加行号。
        "progress\r".repeat(105) + "done\r",
        ...Array(5291).fill("ok"),
        ...tail,
    ].join("\n");
    for (const location of ["尾部预览第 1148 行", "归档第 6440 行"]) {
        const panel = {
            ...Monitor,
            setup(props, context) {
                const state = Monitor.setup(props, context);
                state.logs.value = [{ attemptId: "a", output }];
                state.attempt.value = "a";
                state.progress.value = {
                    failureReason: "依赖下载超时",
                    recovery: {
                        message: "等待下次定时检查",
                        used: 1,
                        limit: 2,
                        earliestAt: 1700000000000,
                    },
                    projectTests: {
                        stages: [],
                        current: {
                            status: "NOT_CONFIGURED",
                            label: "未配置",
                            passed: 0,
                        },
                    },
                };
                if (location.startsWith("归档")) state.archive.value = archive;
                return state;
            },
        };
        const html = await renderToString(
            h(panel, {
                buildId: "abc",
                initialTask: {
                    id: "abc",
                    state: "FAILED",
                    failureStage: "custom-stage-1",
                },
            }),
        );
        assert.ok(html.includes("失败原因 · 依赖下载超时"));
        assert.match(
            html,
            /调度补试[\s\S]*已用 1 次[\s\S]*剩余 1 次[\s\S]*最早可补试[\s\S]*等待下次定时检查/,
        );
        assert.ok(html.includes("项目测试 · 未配置"));
        assert.ok(html.includes("疑似网络连接 · " + location));
        assert.ok(
            html.includes(
                location + " · TimeoutError: The read operation timed out",
            ),
        );
    }
});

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

test("环境诊断区分版本冲突、镜像获取与构建指令", () => {
    const evidence = diagnoseLog(
        ["Tool version mismatch: expected 22 but got 20"],
        0,
        1,
    );
    assert.equal(evidence.category, "工具版本不符");
    assert.match(evidence.suggestion, /项目构建环境/);
    assert.equal(
        diagnoseLog(["Unable to prepare the locked build image"], 0, 1)
            .category,
        "构建镜像不可用",
    );
    assert.equal(
        diagnoseLog(["#12 [compile 2/4] RUN echo Tool version mismatch"], 0, 1),
        undefined,
    );
});

test("依赖准备失败时区分来源、锁文件、出口和断网缓存", () => {
    for (const [message, category] of [
        ["npm lock omits resolved.", "依赖锁不完整"],
        ["npm lock omits integrity.", "依赖锁不完整"],
        [
            "A dependency is missing a supported integrity digest.",
            "依赖锁不完整",
        ],
        [
            "Provide a composer.lock with exact dependency versions.",
            "依赖锁不完整",
        ],
        [
            "Only standard pnpm tarballs with integrity are supported.",
            "依赖来源不支持",
        ],
        [
            "Only HTTPS tarballs from the public npm registry are allowed.",
            "依赖来源不支持",
        ],
        ["Cannot reach public registry registry.npmjs.org.", "依赖源连接失败"],
        ["npm error code ENOTCACHED", "离线依赖不完整"],
        ["module lookup disabled by GOPROXY=off", "离线依赖不完整"],
        ["Cannot access central in offline mode", "离线依赖不完整"],
    ]) {
        const finding = diagnoseLog(
            ["DependencyArchiveError: " + message],
            0,
            1,
        );
        assert.equal(finding?.category, category, message);
        assert.ok(finding.suggestion.length > 10);
    }
});

test("任务详情和工作流分别显示当前及历史尝试的项目测试结论，旧任务缺证据时不显示通过", async (t) => {
    const vite = await createServer({
        root: fileURLToPath(new URL("../", import.meta.url)),
        server: { middlewareMode: true, hmr: false, watch: null, ws: false },
        optimizeDeps: { noDiscovery: true },
    });
    t.after(() => vite.close());
    const { default: Monitor } = await vite.ssrLoadModule(
        "/src/components/WorkflowBuildMonitor.vue",
    );
    const report = {
        stages: ["custom-stage-2"],
        current: { status: "PASSED", label: "通过", passed: 1 },
        attempts: { first: { status: "FAILED", label: "失败", passed: 0 } },
    };
    const render = (
        projectTests,
        attempt = "",
        detailed = false,
        running = false,
    ) =>
        renderToString(
            h(
                {
                    ...Monitor,
                    setup(props, context) {
                        const state = Monitor.setup(props, context);
                        state.progress.value = {
                            task: {
                                id: "task",
                                state: running ? "RUNNING" : "SUCCEEDED",
                            },
                            phase: running ? "custom-stage-2" : null,
                            projectTests,
                        };
                        state.attempt.value = attempt;
                        return state;
                    },
                },
                { buildId: "task", detailed },
            ),
        );
    for (const detailed of [false, true]) {
        assert.match(
            await render(report, "", detailed),
            /项目测试 · 通过.*1\/1/s,
        );
        assert.match(
            await render(report, "first", detailed),
            /项目测试 · 失败/,
        );
        assert.match(
            await render(undefined, "", detailed),
            /项目测试 · 未确认/,
        );
        assert.match(
            await render(
                {
                    ...report,
                    stages: [],
                    current: {
                        status: "NOT_CONFIGURED",
                        label: "未配置",
                        passed: 0,
                    },
                },
                "",
                detailed,
            ),
            /项目测试 · 未配置/,
        );
        assert.match(
            await render(
                {
                    ...report,
                    current: {
                        status: "PENDING",
                        passed: 0,
                        label: "等待结果",
                    },
                },
                "",
                detailed,
                true,
            ),
            /项目测试 · 执行中/,
        );
    }
});

test("区分 Git 归档能力、Docker 挂载和 pip 无匹配版本，定位到原始失败行", () => {
    for (const [line, category] of [
        ["错误：未知选项 `mtime=2030-01-01T00:00:00Z'", "Git 归档参数不兼容"],
        [
            "error: unknown option 'mtime=2030-01-01T00:00:00Z'",
            "Git 归档参数不兼容",
        ],
        [
            "invalid mount config for type bind: bind source path does not exist",
            "Docker 挂载失败",
        ],
        [
            "#21 74.13 ERROR: Could not find a version that satisfies the requirement demo==1.2 (from versions: none)",
            "Python 依赖无匹配版本",
        ],
        [
            "ERROR: No matching distribution found for another-tool==3.4",
            "Python 依赖无匹配版本",
        ],
    ]) {
        const match = diagnoseLog(["prepare", line], 1, 2);
        assert.equal(match?.category, category);
        assert.equal(match.line, 1);
    }
    assert.equal(
        diagnoseLog(
            [
                "#1 [tool 2/4] RUN echo 'ERROR: No matching distribution found for fake'",
            ],
            0,
            1,
        ),
        undefined,
    );
});

test("新预检失败类型在完整归档定位到实际报错步骤，排除上一阶段成功的重试", () => {
    for (const [stage, original] of [
        ["source-archive", "custom-stage-1"],
        ["docker-mount", "custom-stage-2"],
        ["dependency-auth", "custom-stage-2"],
        ["dependency-transient", "custom-stage-1"],
        ["docker-transient", "prepare-toolchain"],
        ["resource-exhausted", "build-spk"],
    ]) {
        const lines = [
            "--- fetch-source (0 ms) ---",
            "timeout",
            "--- " + original + " (123 ms) ---",
            "error",
            "Build abc stage=" + stage + " failed (Example)",
        ];
        assert.deepEqual(stageRange(lines, stage), [2, 5]);
        assert.deepEqual(stageRange(lines, "dependency-missing"), [5, 5]);
    }
});
