import { test } from "node:test";
import assert from "node:assert/strict";
import { followsResource, pythonResourceDefaults, resourcePin } from "../src/utils/workflowResources.ts";

const base = { path: "uv.lock", sourceMode: "wheels" };
const arm = "linux/arm64;python=3.12.16";
test("Python 资源只沿用流程选定的架构和已锁定的解释器", () => {
    assert.deepEqual(pythonResourceDefaults([], []), base);
    assert.deepEqual(pythonResourceDefaults(["armv8"], [arm, arm]), {
        ...base,
        platform: "linux-aarch64",
        python: "cp312",
    });
    assert.deepEqual(
        pythonResourceDefaults(["x86_64"], ["linux/amd64;node=22"]),
        { ...base, platform: "linux-x86_64" },
    );
    assert.deepEqual(pythonResourceDefaults([], ["linux/amd64;python=3.9"]), {
        ...base,
        platform: "linux-x86_64",
        python: "cp39",
    });
});
test("矩阵目标、版本冲突和不完整版本要求人工确认", () => {
    assert.deepEqual(pythonResourceDefaults(["x86_64 armv8"], [arm]), {
        ...base,
        python: "cp312",
    });
    assert.deepEqual(
        pythonResourceDefaults(["armv8"], [arm, "linux/arm64;python=3.11.1"]),
        { ...base, platform: "linux-aarch64" },
    );
    assert.deepEqual(
        pythonResourceDefaults(["noarch"], ["linux/arm64;python=3"]),
        { ...base, platform: "linux-aarch64" },
    );
    assert.deepEqual(pythonResourceDefaults(["unknown"], []), base);
});

test("可跟随的 Release 资源初次选择仍固定，其他来源不提供跟随开关", () => {
    const resource = {
        id: "sample",
        revisionId: "first",
        revision: 1,
        name: "Example",
        type: "RELEASE",
        location: { sha256: "a".repeat(64), trackLatest: true },
    };
    assert.equal(resourcePin(resource).followLatest, false);
    assert.equal(resourcePin({ ...resource, type: "DIRECT" }).followLatest, undefined);
    assert.equal(resourcePin({ ...resource, location: {} }).followLatest, undefined);
});

test("独立工作区仅允许选中跟随资源的触发入口按变化运行", () => {
    const steps = [
        { id: "a", kind: "SCRIPT", after: [] },
        { id: "b", kind: "RESOURCE", value: "RELEASE", after: ["a"],
          settings: { resource: { followLatest: true } } },
        { id: "c", kind: "RESOURCE", value: "RELEASE", after: [],
          settings: { resource: { followLatest: false } } },
    ];
    assert.equal(followsResource(steps, ["c"]), false);
    assert.equal(followsResource(steps, ["a"]), true);
    assert.equal(followsResource(steps.toReversed(), ["a"]), true);
    assert.equal(followsResource(steps, []), false);
    assert.equal(followsResource(steps), true);
    assert.equal(followsResource([steps[2]]), false);
});
