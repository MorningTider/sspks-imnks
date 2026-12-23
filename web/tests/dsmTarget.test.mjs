import test from "node:test";
import assert from "node:assert/strict";
import { modelArchitecture, validArchitecture } from "../src/utils/dsmTarget.ts";

test("DSM 机型标识保留 +，正确提取芯片和 CPU 家族", () => {
    assert.equal(modelArchitecture("synology_r1000_923+"), "r1000");
    assert.equal(modelArchitecture("SYNOLOGY_RTD1619B_223"), "rtd1619b");
    assert.equal(modelArchitecture("synology_x86_64_virtualdsm"), "x86_64");
    assert.equal(modelArchitecture("synology_newchip_rp+"), "newchip");
    for (const invalid of ["DS920+", "synology_123_", "synology_cpu_../x", "synology_noarch_920+"]) {
        assert.equal(modelArchitecture(invalid), null);
    }
    assert.equal(validArchitecture("armada38x"), true);
    assert.equal(validArchitecture("rm /"), false);
});
