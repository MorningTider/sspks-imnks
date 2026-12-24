import assert from "node:assert/strict";
import { test } from "node:test";
import { parseUpgradePolicy } from "../src/utils/upgradePolicy.ts";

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
