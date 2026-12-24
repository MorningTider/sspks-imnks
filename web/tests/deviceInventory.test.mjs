import test from "node:test";
import assert from "node:assert/strict";
import {matchInventory,snapshotStale} from "../src/utils/deviceInventory.ts";

test("同名套件按 ID 区分，仅显示相同 SHA-256 的最新预检",()=>{
    const current={name:"示例服务",packageId:"old"};
    const next={name:"示例服务",packageId:"new",sha256:"fixed"};
    const last={packageId:"new",sha256:"fixed",checkedAt:7};
    const rows=matchInventory([current],[next],[{...last,checkedAt:9,sha256:"old"},last,{...last,checkedAt:6}]);
    assert.equal(rows.length,2);
    assert.equal(rows[0].current,undefined);
    assert.equal(rows[0].report,last);
    assert.equal(rows[1].candidate,undefined);
    assert.equal(rows[1].current,current);
});
test("离线、过期和明显超前的采集时间不作为实时状态",()=>{
    assert.equal(snapshotStale(500000,"ONLINE",500100),false);
    assert.equal(snapshotStale(500000,"OFFLINE",500100),true);
    assert.equal(snapshotStale(500000,"ONLINE",900000),true);
    assert.equal(snapshotStale(500000,"ONLINE",400000),true);
});
