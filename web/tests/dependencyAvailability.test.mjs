import assert from "node:assert/strict";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { h } from "vue";
import { renderToString } from "vue/server-renderer";
import { checkPackageInfo } from "../src/utils/packageInfoValidation.ts";
import { infoFieldOwner, readInfoField } from "../src/utils/packageInfo.ts";
import {
    matchesCandidate,
    choiceLabel,
    dependencyConclusion,
    needsAttention,
} from "../src/utils/dependencyAvailability.ts";

const vite = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => vite.close());

const candidate = {
    artifactId: "a/1",
    packageId: "sample",
    version: "1.0",
    sha256: "a".repeat(64),
};
const device = {
    id: "nas+1",
    name: "测试设备",
    enabled: true,
    status: "ONLINE",
    snapshot: { packages: [] },
};
const base = {
    packageId: "engine",
    path: "sample > engine",
    requirement: ">=1.1",
    kind: "REQUIRED",
    installedVersion: "1.0",
    stableVersion: "1.2",
    channel: "TEST",
    channelVersion: "1.3",
    externalName: "社区源",
    externalVersion: "1.4",
    selectedSource: "CHANNEL",
    selectedVersion: "1.3",
    verdict: "PASS",
    reason: "订阅版本满足",
};
const installed = {
    ...base,
    packageId: "existing",
    selectedSource: "INSTALLED",
    installedVersion: "1.2",
    selectedVersion: "1.2",
    reason: "已安装的版本满足",
};
const warning = {
    ...base,
    packageId: "optional",
    kind: "RECOMMENDED",
    selectedSource: null,
    selectedVersion: null,
    verdict: "WARNING",
    reason: "推荐依赖不可用",
};
const conflict = {
    ...base,
    packageId: "other",
    kind: "CONFLICT",
    selectedSource: null,
    selectedVersion: null,
    verdict: "BLOCKED",
    reason: "存在冲突套件",
};
const report = {
    ...candidate,
    deviceId: device.id,
    checkedAt: Date.now(),
    sampledAt: Date.now() - 1000,
    canPublish: true,
    externalChecked: true,
    installationOrder: ["runtime 2.0", "engine 1.3"],
    warnings: [],
    items: [base, installed, warning],
};

async function view(
    path = "/src/components/DependencyAvailabilityDialog.vue",
    props = {},
) {
    const { default: Page } = await vite.ssrLoadModule(path);
    let state;
    const wrapper = {
        ...Page,
        setup(p, context) {
            state ??= Page.setup(p, context);
            return state;
        },
    };
    const render = () => renderToString(h(wrapper, props));
    await render();
    return { state, render };
}

function mockFetch(t, next) {
    const urls = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        urls.push(url);
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        assert.equal(options.headers.get("X-CSRF"), "test");
        assert.equal(options.method, "POST");
        assert.equal(options.body, undefined);
        return next();
    });
    return urls;
}

test("依赖来源可用与已安装分别标识，推荐项不阻断", () => {
    assert.equal(choiceLabel(base), "需先安装");
    assert.equal(
        choiceLabel({ ...base, selectedSource: "EXTERNAL" }),
        "需先安装",
    );
    assert.equal(choiceLabel(installed), "已满足");
    assert.equal(choiceLabel(warning), "提醒");
    assert.equal(choiceLabel(conflict), "阻断");
    assert.equal(choiceLabel({ ...conflict, verdict: "PASS" }), "无冲突");
    assert.deepEqual([...report.items, conflict].filter(needsAttention), [
        base,
        warning,
        conflict,
    ]);
    assert.equal(
        dependencyConclusion({
            ...report,
            installationOrder: [],
            items: [warning],
        }),
        "当前设备未发现依赖阻断",
    );
    assert.equal(
        dependencyConclusion({ ...report, installationOrder: [], items: [] }),
        "未发现适用的运行依赖",
    );
    for (const key of [
        "deviceId",
        "artifactId",
        "packageId",
        "version",
        "sha256",
    ])
        assert.equal(
            matchesCandidate(
                { ...report, [key]: "other" },
                device.id,
                candidate,
            ),
            false,
        );
});

test("仅主动分析时读取目录，并发点击只发送一次，展示顺序、订阅和第三方比较", async (t) => {
    const urls = mockFetch(t, () => Response.json({ data: report }));
    const { state, render } = await view();
    assert.deepEqual(urls, []);
    await Promise.all([
        state.inspect(device, candidate),
        state.inspect(device, candidate),
    ]);
    assert.deepEqual(urls, [
        "/api/public/csrf",
        "/api/admin/devices/nas%2B1/dependency-availability/a%2F1",
    ]);
    const html = await render();
    assert.match(html, /测试设备/);
    assert.match(html, /公开发布另行校验/);
    assert.match(html, /必需依赖可获取，需先安装/);
    assert.match(html, /runtime 2.0.*engine 1.3/s);
    assert.match(html, /测试版/);
    assert.match(html, /社区源/);
    assert.match(html, /推荐依赖不可用/);
    assert.match(html, /已安装的版本满足/);
    state.onlyIssues.value = true;
    const filtered = await render();
    assert.doesNotMatch(filtered, /已安装的版本满足/);
    assert.match(filtered, /推荐依赖不可用/);
    assert.match(filtered, /订阅版本满足/);
});

test("公开目录标出群晖官方来源，与第三方供源区分", async (t) => {
    mockFetch(t, () =>
        Response.json({
            data: {
                ...report,
                items: [
                    {
                        ...base,
                        selectedSource: "SYNOLOGY",
                        externalName: "群晖下载中心",
                    },
                    { ...base, selectedSource: "EXTERNAL" },
                ],
            },
        }),
    );
    const { state, render } = await view();
    await state.inspect(device, candidate);
    assert.match(await render(), /群晖下载中心.*群晖官方.*社区源.*第三方源/s);
});

test("过期清单、冲突和目录警告明确标注，阻断时绝不展示安装顺序", async (t) => {
    mockFetch(t, () =>
        Response.json({
            data: {
                ...report,
                sampledAt: report.checkedAt - 300001,
                canPublish: false,
                warnings: ["第三方目录超时"],
                items: [conflict],
            },
        }),
    );
    const { state, render } = await view();
    await state.inspect(device, candidate);
    const html = await render();
    assert.match(html, /清单已过期/);
    assert.match(html, /当前设备有依赖阻断/);
    assert.match(html, /第三方目录超时/);
    assert.match(html, /存在冲突套件/);
    assert.doesNotMatch(html, /runtime 2.0|建议安装顺序/);
});

test("请求失败及摘要不匹配时清空上次的分析，允许重试", async (t) => {
    const results = [
        Response.json({ data: report }),
        Response.json({ msg: "设备离线" }, { status: 409 }),
        Response.json({ data: { ...report, sha256: "b".repeat(64) } }),
        Response.json({
            data: {
                ...report,
                items: [],
                installationOrder: [],
                externalChecked: false,
            },
        }),
    ];
    mockFetch(t, () => results.shift());
    const { state, render } = await view();
    await state.inspect(device, candidate);
    await state.refresh();
    assert.match(await render(), /设备离线/);
    assert.doesNotMatch(await render(), /订阅版本满足/);
    await state.refresh();
    assert.match(await render(), /无法核对设备与候选包/);
    await state.refresh();
    const html = await render();
    assert.match(html, /未发现适用的运行依赖/);
    assert.match(html, /未查询第三方目录/);
    assert.doesNotMatch(html, /无法核对设备|依赖明细/);
});

test("候选列表和草稿详情共享分析入口，不随清单展示请求第三方源", async (t) => {
    globalThis.location = new URL("https://platform.invalid");
    t.after(() => delete globalThis.location);
    const urls = mockFetch(t, () => Response.json({ data: report }));
    const page = await view("/src/pages/AdminDevicesPage.vue");
    page.state.devices.value = [device];
    page.state.selectedId.value = device.id;
    page.state.candidates.value = [{ ...candidate, name: "示例" }];
    assert.doesNotMatch(await page.render(), /示例 分析依赖/);
    page.state.inventoryOpen.value = true;
    assert.match(await page.render(), /示例 分析依赖/);
    const panel = await view("/src/components/DeviceAcceptancePanel.vue", {
        ...candidate,
        device,
        state: "DRAFT",
        locked: false,
    });
    assert.match(await panel.render(), /分析依赖/);
    assert.deepEqual(urls, []);
});

test("推荐项单独写入 INFO，与 DSM 必需依赖互不覆盖，空值可移除", async () => {
    const key = "sspks_recommend_packages";
    const original = 'install_dep_packages="engine>=1.2"\n';
    let updated;
    const { state, render } = await view(
        "/src/components/BuildPackageMetadataFields.vue",
        {
            modelValue: original,
            "onUpdate:modelValue": (value) => (updated = value),
        },
    );
    assert.match(await render(), /推荐依赖（可选）/);
    assert.equal(infoFieldOwner(key), "从属套件");
    state.recommended.value = "optional >= 2_1-3:decoder";
    assert.equal(readInfoField(updated, key), "optional >= 2_1-3:decoder");
    assert.equal(readInfoField(updated, "install_dep_packages"), "engine>=1.2");
    const invalid = (value) =>
        checkPackageInfo(key + '="' + value + '"').some(
            (issue) => issue.key === key,
        );
    assert.equal(invalid(readInfoField(updated, key)), false);
    assert.equal(invalid(""), false);
    for (const value of [
        "a::b",
        ".invalid",
        "lib>v1",
        "d>=" + "1".repeat(97),
        Array(129).fill("extra").join(":"),
    ])
        assert.equal(invalid(value), true);
    const loaded = await view(
        "/src/components/BuildPackageMetadataFields.vue",
        {
            modelValue: updated,
            "onUpdate:modelValue": (value) => (updated = value),
        },
    );
    loaded.state.recommended.value = "";
    assert.equal(readInfoField(updated, key), "");
    assert.equal(readInfoField(updated, "install_dep_packages"), "engine>=1.2");
});

test("测试机可下载基线与目标清单，生产设备不显示导出入口", async (t) => {
    const plan = {
        id: "fixture", deviceId: device.id, environment: "TEST", expiresAt: Date.now() + 60000,
        steps: [{packageId:candidate.packageId, target:candidate,
            baseline:{artifactId:"old",version:"0.9",sha256:"c".repeat(64)}}],
    };
    const answers=[report,plan,report];
    const calls=mockFetch(t,()=> Response.json({data:answers.shift()}));
    const { state, render } = await view();
    await state.inspect({...device, environment:"TEST"},candidate);
    assert.match(await render(),/生成测试计划/);
    await state.preparePlan();
    assert.match(calls.at(-1), /nas%2B1\/dependency-availability\/a%2F1\/test-plan$/);
    const screen=await render();
    assert.match(screen,/回退包 0.9/);
    assert.match(screen,/a%2F1\/runtime-checks\/file/);
    assert.match(screen, /计划 SHA-256\s+[a-f0-9]{64}/);
    await state.inspect({...device,environment:"PRODUCTION"},candidate);
    assert.doesNotMatch(await render(),/生成测试计划|回退包/);
});

test("服务器列表进入详情才可操作，清单十条一页且独立筛选", async () => {
    const page = await view("/src/pages/AdminDevicesPage.vue");
    page.state.devices.value = [{ ...device, name: "测试主机" }];
    const list = await page.render();
    assert.match(list, /添加服务器/);
    assert.match(list, /测试主机/);
    assert.doesNotMatch(
        list,
        /同步清单|检测主机|SSH 指纹|命令行|查看 测试主机 的套件清单/,
    );
    const packages = Array.from({ length: 55 }, (_, i) => ({
        packageId: "item-" + i,
        name: "项目" + i,
        version: "1",
        status: "RUNNING",
        ports: [],
    }));
    const { state } = await view("/src/components/DeviceInventoryTable.vue", {
        channel: "SSH",
        device: { ...device, snapshot: { packages } },
        candidates: [{ ...candidate, name: "候选" }],
        checks: [],
        agentReady: false,
        busy: false,
        stale: false,
    });
    assert.equal(state.visibleRows.value.length, 10);
    assert.equal(state.pageCount.value, 6);
    state.page.value = 6;
    assert.equal(state.visibleRows.value.length, 6);
    state.page.value = 1;
    state.filter.value = "available";
    assert.equal(state.visibleRows.value[0].packageId, "sample");
    state.filter.value = "installed";
    state.keyword.value = "ITEM-53";
    assert.equal(state.visibleRows.value.length, 1);
    assert.equal(state.visibleRows.value[0].packageId, "item-53");
});
