import assert from "node:assert/strict";
import { test } from "node:test";
import {
    lifecyclePreview,
    parseUpgradePolicy,
} from "../src/utils/upgradePolicy.ts";

test("升级策略可跨项目复用，无需套件名称或 ID", () => {
    for (const policy of [
        { paths: ["state/*.db", "conf"] },
        {
            paths: [],
            rules: {
                checkPorts: [3210],
                scriptBackup: { pointer: ".last", requiredEntries: ["config"] },
                versionMode: "APPLICATION",
                versionField: "app.version",
            },
            healthPort: 3210,
            healthPath: "/info",
        },
    ]) {
        assert.deepEqual(parseUpgradePolicy(JSON.stringify(policy)), policy);
    }
});

test("拒绝将完整项目、未知规则或类型错误的路径当作升级策略", () => {
    for (const input of [
        { paths: ["config"], packageId: "Other" },
        { paths: [], rules: { unknown: true } },
        { paths: [], rules: { checkPorts: ["tcp"] } },
        {
            paths: [],
            rules: { scriptBackup: { pointer: ".copy", archive: "dir.tar" } },
        },
        { paths: [null] },
    ]) {
        assert.throws(() => parseUpgradePolicy(JSON.stringify(input)));
    }
});

test("按生命周期策略预览脚本和权限，保留旧策略的检查范围", () => {
    const policy = {
        paths: ["data"],
        rules: {
            lifecycle: {
                persistentPaths: ["data/files"],
                minimumVersion: "2.4-5",
                minimumFreeMiB: 1024,
                protectUninstall: true,
                allowRestore: true,
                verifyStart: true,
                verifyStop: true,
            },
        },
        healthPort: 2300,
        healthPath: "/ready",
    };
    assert.deepEqual(parseUpgradePolicy(JSON.stringify(policy)), policy);
    const { hooks, access } = lifecyclePreview(policy, false);
    assert.deepEqual(
        hooks.map((hook) => hook.name),
        [
            "preinst",
            "postinst",
            "preupgrade",
            "postupgrade",
            "start-stop-status",
            "preuninst",
            "sspks-restore",
        ],
    );
    assert.match(hooks[2].action, /2\.4-5/);
    assert.match(hooks[4].action, /status/);
    assert.doesNotMatch(hooks[4].action, /清理/);
    assert.match(access.join(" "), /2300/);
    const old = lifecyclePreview({ paths: ["config"] }, true);
    assert.deepEqual(
        old.hooks.map((hook) => hook.name),
        ["preupgrade", "postupgrade", "start-stop-status"],
    );
    assert.match(old.hooks[2].action, /清理/);
});

test("生命周期导入拒绝越界路径、未知动作和缺少前置条件的策略", () => {
    for (const lifecycle of [
        { persistentPaths: ["../data"] },
        { persistentPaths: ["settings/*.db"] },
        { protectUninstall: true },
        { allowRestore: true },
        { verifyStart: "true" },
        { minimumFreeMiB: 0 },
        { minimumVersion: "latest" },
        { verifyStop: true, run: "something" },
    ]) {
        assert.throws(() =>
            parseUpgradePolicy(
                JSON.stringify({ paths: [], rules: { lifecycle } }),
            ),
        );
    }
});

test("自动恢复只接受单个顶层目录，预览显示切换范围和失败后的复核", () => {
    const lifecycle = { allowRestore: true, verifyStart: true, restoreOnStartFailure: true };
    const policy = { paths: ["state"], rules: { lifecycle } };
    assert.deepEqual(parseUpgradePolicy(JSON.stringify(policy)), policy);
    const preview = lifecyclePreview(policy, false);
    assert.match(preview.hooks.find(h => h.name === "start-stop-status").action, /恢复 state.*复核/);
    assert.match(preview.access.join(" "), /原子交换/);
    for (const changes of [
        { paths: [] }, { paths: ["*.db"] }, { paths: ["a/b"] }, { paths: ["a", "b"] },
        { rules: { lifecycle, optionalPaths: ["log"] } },
        { rules: { lifecycle, scriptBackup: { archive: "b.tar", requiredEntries: ["conf"] } } },
        { rules: { lifecycle: { ...lifecycle, verifyStart: false } } },
        { rules: { lifecycle: { ...lifecycle, allowRestore: false } } },
    ]) assert.throws(() => parseUpgradePolicy(JSON.stringify({ ...policy, ...changes })));
});

test("数据库基线独立于文件快照并沿用隔离恢复开关", () => {
    const checks = [{table:"records",keyColumn:"id",keyValue:1,valueColumn:"title"}];
    const lifecycle = {allowRestore:true};
    const database = {engine:"SQLITE",file:"db/data.db",checks};
    const policy = {paths:[],rules:{database,lifecycle}};
    const server = {engine:"POSTGRESQL",name:"demo",profile:"origin",restoreProfile:"isolated",checks};
    for(const value of [database,server,{...server,engine:"MYSQL"}]) {
        const input = {paths:[],rules:{database:value,lifecycle}};
        assert.deepEqual(parseUpgradePolicy(JSON.stringify(input)),input);
        const preview = lifecyclePreview(input,true);
        assert.match(preview.hooks[0].action,/一致性备份/);
        assert.match(preview.hooks.find(h=>h.name==="start-stop-status").action,/指定记录.*清理/);
    }
    for(const db of [
        {...database,file:"../data.db"}, {...database,checks:[]}, {...server,profile:"isolated"},
        {...server,password:"refused"}, {...server,checks:[{table:"records;"}]},
        {...server,checks:[{table:"records",keyValue:"foo"}]},
    ]) assert.throws(()=>parseUpgradePolicy(JSON.stringify({paths:[],rules:{database:db,lifecycle}})));
    for(const paths of [["db"],["db/*.db"],["db/data.db-wal"]])
        assert.throws(()=>parseUpgradePolicy(JSON.stringify({...policy,paths})));
});
