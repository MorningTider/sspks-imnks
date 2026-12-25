import { test } from "node:test";
import assert from "node:assert/strict";
import {
    dockerEngines,
    dockerStatus,
    formatStorage,
    storageTotal,
    summarizeStorage,
} from "../src/utils/storage.ts";

test("共享 Docker 引擎只列一次，使用最新的上报，不混入平台文件占用", () => {
    const old = {
        status: "READY",
        engine: "shared",
        cacheBytes: 500,
        checkedAt: 10,
        stale: true,
    };
    const latest = { ...old, cacheBytes: 0, checkedAt: 20, stale: false };
    const groups = dockerEngines([
        { name: "arm", docker: old },
        { name: "x86", docker: latest },
        { name: "mirror", docker: old },
        { name: "disabled" },
        { name: "busy", docker: { status: "TIMEOUT" } },
    ]);
    assert.equal(groups.length, 3);
    assert.deepEqual(groups[0].names, ["arm", "x86", "mirror"]);
    assert.equal(formatStorage(groups[0].sample.cacheBytes), "0 B");
    assert.equal(dockerStatus(groups[0].sample), "已采集");
    assert.equal(dockerStatus(groups[1].sample), "未上报");
    assert.equal(dockerStatus(groups[2].sample), "采集超时");
    assert.equal(dockerStatus(old), "已采集 · 已过期");
    assert.equal(dockerStatus({ status: "DEFERRED" }), "等待采集");
});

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
