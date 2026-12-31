import test from "node:test";
import assert from "node:assert/strict";
import {
    releaseScope,
    affectedDevices,
    choices,
    readyToApply,
    sameTargets,
    offer,
    validProtection,
    normalizeCertificate,
    protectionSummary,
} from "../src/utils/releaseChannels.ts";

const devices = [
    { id: "a", groupName: "实验", name: "同名" },
    { id: "b", groupName: "实验", name: "同名" },
    { id: "c", groupName: "", name: "同名" },
    { id: "d", groupName: "其他", name: "同名" },
];

test("批次成员减少会标明实际阈值，旧版与缺反馈不计入异常", () => {
    const guard = {
        members: 2,
        threshold: 2,
        failed: 1,
        unknown: 1,
        feedback: "OTHER_VERSION",
    };
    const description = protectionSummary({
        policy: "PAUSE",
        failureThreshold: 3,
        guard,
    });
    assert.match(description, /2 台异常自动暂停/);
    assert.match(description, /原设 3/);
    assert.match(description, /1 台缺反馈/);
    assert.match(description, /版本不符/);
});
const selected = affectedDevices(devices, {
    deviceIds: ["b", "d"],
    groupNames: ["实验", ""],
});
const preview = {
    canApply: true,
    fingerprint: "abc",
    devices: [{ deviceId: "b" }, { deviceId: "a" }, { deviceId: "d" }],
};

test("组合选择只按设备标识去重，空分组不会误选未分组设备", () => {
    assert.deepEqual(
        selected.map((d) => d.id),
        ["a", "b", "d"],
    );
    assert.equal(sameTargets(selected, preview), true);
    assert.equal(readyToApply(selected, preview), true);
});

test("缺少预览凭据、存在异常、重复行或组员变化时阻止确认", () => {
    assert.equal(
        readyToApply(selected, { ...preview, fingerprint: "" }),
        false,
    );
    assert.equal(
        readyToApply(selected, { ...preview, canApply: false }),
        false,
    );
    for (const first of [
        { deviceId: "b", problem: "机型不兼容" },
        { deviceId: "c" },
        { deviceId: "a" },
    ]) {
        const changed = {
            ...preview,
            devices: [first, ...preview.devices.slice(1)],
        };
        assert.equal(readyToApply(selected, changed), false);
    }
    assert.equal(readyToApply(devices, preview), false);
    assert.equal(readyToApply([], { ...preview, devices: [] }), false);
});

test("开发和测试只展示同套件已审核或已发布版本，稳定仅展示已发布版本", () => {
    const files = ["DRAFT", "APPROVED", "PUBLISHED", "UNLISTED", "PURGED"].map(
        (state) => ({ state, package_id: "demo" }),
    );
    files.push({ state: "PUBLISHED", package_id: "other" });
    for (const channel of ["DEVELOPMENT", "TEST"]) {
        assert.deepEqual(choices(files, "demo", channel), files.slice(1, 3));
    }
    assert.deepEqual(choices(files, "demo", "STABLE"), [files[2]]);
    assert.equal(offer(null), "无订阅");
    assert.equal(
        offer({ paused: true, channel: "STABLE", version: "1.0" }),
        "稳定版 · 1.0 · 已暂停",
    );
});

test("混合选择时按组授权，暂停和撤销只选已订阅的组员", () => {
    const pins = new Map([
        ["a", {}],
        ["c", {}],
    ]);
    const assign = releaseScope(
        devices,
        pins,
        "ASSIGN",
        ["a", "d"],
        ["实验", "无此组"],
    );
    assert.deepEqual(assign.deviceIds, ["d"]);
    assert.deepEqual(assign.groupNames, ["实验"]);
    assert.deepEqual(
        affectedDevices(assign.eligible, assign).map((d) => d.id),
        ["a", "b", "d"],
    );
    for (const action of ["REVOKE", "PAUSE"]) {
        const change = releaseScope(
            devices,
            pins,
            action,
            ["c", "d"],
            ["实验", "其他"],
        );
        assert.deepEqual(change.groupNames, ["实验"]);
        assert.deepEqual(
            affectedDevices(change.eligible, change).map((d) => d.id),
            ["a", "c"],
        );
    }
});

test("灰度阈值不能超过设备数，绑定需要指定单台和一个有效证书", () => {
    const target = {
        action: "ASSIGN",
        policy: "PAUSE",
        failureThreshold: 2,
        deviceIds: ["a"],
        groupNames: [],
    };
    assert.equal(validProtection(target, 1), false);
    assert.equal(validProtection(target, 2), true);
    const digest = normalizeCertificate(Array(32).fill("AA").join(":"));
    assert.equal(digest, "aa".repeat(32));
    const binding = {
        action: "BIND",
        deviceIds: ["a"],
        groupNames: [],
        certificateSha256: digest,
    };
    assert.equal(validProtection(binding, 1), true);
    assert.equal(
        validProtection({ ...binding, certificateSha256: "abc" }, 1),
        false,
    );
    assert.equal(
        validProtection({ ...binding, groupNames: ["test"] }, 1),
        false,
    );
    assert.match(
        protectionSummary({
            policy: "OFF",
            lastAction: "ROLLBACK_BLOCKED",
            certificateSha256: digest,
        }),
        /回退受阻.*绑定/,
    );
});
