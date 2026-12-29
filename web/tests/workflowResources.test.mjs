import { test } from "node:test";
import assert from "node:assert/strict";
import { pythonResourceDefaults } from "../src/utils/workflowResources.ts";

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
