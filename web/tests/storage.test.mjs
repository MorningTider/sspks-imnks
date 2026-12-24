import { test } from "node:test";
import assert from "node:assert/strict";
import {
    formatStorage,
    storageTotal,
    summarizeStorage,
} from "../src/utils/storage.ts";

test("卷容量不相加，日志包含在数据库中，缺失值与零值分别显示", () => {
    assert.equal(formatStorage(null), "未测量");
    assert.equal(formatStorage(0), "0 B");
    assert.equal(formatStorage(1536), "1.5 KiB");
    assert.equal(
        storageTotal([
            { kind: "DATABASE", bytes: 1024, totalBytes: 8192 },
            { kind: "LOG", bytes: 120, totalBytes: null },
            { kind: "SPK", bytes: 2048, totalBytes: 8192 },
            { kind: "IMAGE", bytes: null, totalBytes: null },
        ]),
        3072,
    );
});

test("同名项目按标识隔离，跨项目共享制品仅计算一次", () => {
    const rows = [
        {
            kind: "SPK",
            projectId: "one",
            project: "示例",
            worker: "node",
            bytes: 10,
        },
        {
            kind: "LOG",
            projectId: "two",
            project: "示例",
            worker: "node",
            bytes: 20,
        },
        {
            kind: "IMAGE",
            projectId: null,
            project: "多个项目共享",
            worker: null,
            bytes: 40,
        },
        {
            kind: "DATABASE",
            projectId: null,
            project: null,
            worker: null,
            bytes: 90,
        },
        {
            kind: "BACKUP",
            projectId: null,
            project: null,
            worker: null,
            bytes: 99,
        },
    ];
    const projects = summarizeStorage(rows, "project");
    assert.deepEqual(
        projects.map((group) => group.bytes),
        [40, 20, 10],
    );
    assert.equal(projects[0].name, "多个项目共享");
    const nodes = summarizeStorage(rows, "worker");
    assert.deepEqual(
        nodes.map((group) => group.bytes),
        [40, 30],
    );
    assert.equal(nodes[1].types.LOG, 20);
});
