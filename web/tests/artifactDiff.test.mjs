import { test } from "node:test";
import assert from "node:assert/strict";
import {
    defaultBase,
    countChanges,
    filterChanges,
} from "../src/utils/artifactDiff.ts";

test("基准版本优先使用同架构已发布文件，跳过当前文件及归档文件", () => {
    const current = { id: "new", arch: "arch1", state: "DRAFT" };
    const archived = { id: "gone", arch: "arch1", state: "ARCHIVED" };
    const alternate = { id: "alternate", arch: "arch2", state: "PUBLISHED" };
    const draft = { id: "other", arch: "arch1", state: "DRAFT" };
    const stable = { id: "stable", arch: "arch1", state: "PUBLISHED" };
    assert.equal(defaultBase([current, archived], current), undefined);
    assert.equal(
        defaultBase([current, archived, alternate, draft], current),
        draft,
    );
    assert.equal(
        defaultBase([current, archived, alternate, draft, stable], current),
        stable,
    );
});

test("权限与其他变化可重叠，过滤路径和分组不改变原始结果", () => {
    const file = { mode: "644", uid: 0, gid: 0 };
    const changes = [
        {
            path: "conf/privilege",
            group: "PRIVILEGE",
            before: file,
            after: file,
        },
        {
            path: "scripts/preupgrade",
            group: "SCRIPT",
            before: file,
            after: { ...file, mode: "755" },
        },
        {
            path: "app",
            group: "PAYLOAD",
            before: file,
            after: { ...file, uid: 1000 },
        },
        { path: "removed", before: file, after: null },
        { path: "added", before: null, after: file },
    ];
    assert.deepEqual(countChanges(changes), {
        added: 1,
        removed: 1,
        modified: 3,
        permissions: 3,
    });
    assert.deepEqual(
        filterChanges(changes, "permissions", "SCRIPT", "UPGRADE"),
        [changes[1]],
    );
    assert.deepEqual(filterChanges(changes, "added", "", ""), [changes[4]]);
    assert.equal(changes.length, 5);
});
