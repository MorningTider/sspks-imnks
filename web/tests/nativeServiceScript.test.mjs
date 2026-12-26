import assert from "node:assert/strict";
import { test } from "node:test";
import { nativeServiceScript, nativeUpgradePolicy } from "../src/utils/nativeServiceScript.ts";

test("启停和升级保护只使用同一个安全数据目录", () => {
    const policy = nativeUpgradePolicy(" app/state ");
    assert.deepEqual(policy.paths, ["app/state"]);
    assert.deepEqual(policy.rules.lifecycle.persistentPaths, policy.paths);
    assert.match(nativeServiceScript("./service", " app/state "), /'app\/state'/);
    assert.deepEqual(nativeUpgradePolicy("").paths, ["data"]);
    for (const path of ["../escape", "/volume1", "data/*", "a".repeat(241)]) {
        assert.throws(() => nativeUpgradePolicy(path));
        assert.throws(() => nativeServiceScript("./app", path));
    }
});

test("启动与就绪检查只追加一次 exec", () => {
    const script = nativeServiceScript(
        "./release/run",
        "data",
        "curl -f localhost",
    );
    for (const prefix of ["exec ", "  exec\t", "exec exec "]) {
        assert.equal(
            nativeServiceScript(
                prefix + "./release/run",
                "data",
                prefix + "curl -f localhost",
            ),
            script,
        );
    }
    assert.match(script, /nohup \/bin\/sh -c 'exec \.\/release\/run'/);
    assert.match(script, /\/bin\/sh -c 'exec curl -f localhost'/);
    assert.throws(() => nativeServiceScript("exec", "data"));
    assert.throws(() => nativeServiceScript("run", "data", "exec  exec"));
    assert.match(
        nativeServiceScript("executor 'exec'", "data"),
        /exec executor /,
    );
});
