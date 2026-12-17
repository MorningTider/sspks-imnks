import assert from "node:assert/strict";
import { test } from "node:test";
import { nativeServiceScript } from "../src/utils/nativeServiceScript.ts";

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
