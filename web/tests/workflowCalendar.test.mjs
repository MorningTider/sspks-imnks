import assert from "node:assert/strict";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { h } from "vue";
import { renderToString } from "vue/server-renderer";

const vite = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => vite.close());
const { default: Picker } = await vite.ssrLoadModule(
    "/src/components/WorkflowCalendarPicker.vue",
);
const { default: Preview } = await vite.ssrLoadModule(
    "/src/components/WorkflowSchedulePreview.vue",
);
const { default: History } = await vite.ssrLoadModule(
    "/src/components/WorkflowScheduleHistory.vue",
);
const { default: Entry } = await vite.ssrLoadModule(
    "/src/components/WorkflowEntryFields.vue",
);
const { default: Cron } = await vite.ssrLoadModule(
    "/src/components/WorkflowCronPicker.vue",
);
const { cronPresets, readCron, writeCron, describeCron } =
    await vite.ssrLoadModule("/src/utils/workflowCron.ts");
const { calendarError, calendarLabel, intervalUnit, defaultCalendar } =
    await vite.ssrLoadModule("/src/utils/workflowCalendar.ts");

const interval = {
    frequency: "INTERVAL",
    intervalMinutes: 180,
    zone: "Asia/Shanghai",
};
const nextAt = Date.UTC(2026, 11, 20, 15, 20);

test("Cron 默认用表单配置，常用计划可从保存的表达式还原", async () => {
    const rule = await edit(defaultCalendar(), (form) =>
        form.chooseFrequency("CRON"),
    );
    assert.equal(rule.cron, "0 0 */3 * * *");
    for (const { cron } of cronPresets) {
        const rendered = await renderToString(
            h(Picker, {
                modelValue: { ...rule, cron },
                disabled: false,
            }),
        );
        assert.match(rendered, /执行日期/);
        assert.match(rendered, /高级编辑/);
        assert.doesNotMatch(rendered, /<input/);
        assert.equal(writeCron(readCron(cron)), cron);
        assert.ok(rendered.includes(describeCron(cron)));
    }
    assert.equal(describeCron("0 0 9,18 * * 1-5"), "工作日 09:00、18:00");
    assert.equal(
        describeCron("0 0 */3 * * *"),
        "每天从 00:00 起，每 3 小时一次",
    );
    assert.equal(
        describeCron("*/15 * * * *"),
        "每天 · 每小时从整点起，每 15 分钟一次",
    );
    assert.equal(describeCron("30 9 L * *"), "每月最后一天 09:30");
});

test("可视化修改日期和多选时间会生成对应的 Cron，切时区保留表达式", async () => {
    let changed;
    const props = {
        modelValue: "0 0 */3 * * *",
        disabled: false,
        "onUpdate:modelValue": (v) => (changed = v),
    };
    const form = {
        ...Cron,
        setup(props, context) {
            const state = Cron.setup(props, context);
            state.changeDate({ target: { value: "workdays" } });
            assert.equal(changed, "0 0 */3 * * 1-5");
            state.update({ hour: "9,17", minute: "15,45", weekday: "6,7" });
        },
        ssrRender() {},
    };
    await renderToString(h(form, props));
    assert.equal(changed, "0 15,45 9,17 * * 6,7");
    assert.equal(describeCron(changed), "周末 09:15、09:45、17:15、17:45");
    const utc = await edit(
        {
            frequency: "CRON",
            cron: changed,
            zone: "Asia/Shanghai",
            nextCheckAt: nextAt,
        },
        (state) => state.chooseZone({ target: { value: "UTC" } }),
    );
    assert.equal(utc.cron, changed);
    assert.equal(utc.nextCheckAt, null);
    assert.equal(utc.zone, "UTC");
});

test("五段 Cron 和工作日范围可回显，复杂表达式保留原文", async () => {
    assert.equal(
        writeCron(readCron("10  9-11 * * MON-FRI")),
        "0 10 9,10,11 * * 1-5",
    );
    assert.equal(writeCron(readCron("5 20 8 1,15 1,7 ?")), "5 20 8 1,15 1,7 *");
    for (const expr of [
        "0 0 8 * * MON#2",
        "0 0 8 * * SUN-SUN",
        "0 0 8 * * 7-7",
        "0 0 12 15 * MON",
        "0 15 9-17/2 * * 1-5",
    ]) {
        assert.equal(readCron(expr), null);
        const html = await renderToString(
            h(Cron, { modelValue: expr, disabled: false }),
        );
        assert.ok(html.includes(expr));
        assert.match(html, /无法用表单完整表示/);
    }
    assert.ok(calendarError({ frequency: "CRON", cron: "* * *" }));
});

async function edit(modelValue, change) {
    let updated;
    const props = {
        modelValue,
        disabled: false,
        "onUpdate:modelValue": (rule) => (updated = rule),
    };
    const form = {
        ...Picker,
        setup(props, context) {
            change(Picker.setup(props, context));
        },
        ssrRender() {},
    };
    await renderToString(h(form, props));
    return updated;
}

test("已保存的日历与旧版检测间隔回显后保持不变", async () => {
    for (const [rule, text] of [
        [{ frequency: "HOURLY", minute: 7 }, "每小时第 07 分"],
        [defaultCalendar(), "每天 09:00"],
        [{ frequency: "WEEKLY", weekdays: [1, 2, 3, 4, 5] }, "工作日 09:00"],
        [{ frequency: "MONTHLY", monthDay: 0 }, "每月最后一天 09:00"],
    ]) {
        const original = Object.freeze({ ...rule, nextCheckAt: nextAt });
        assert.equal(calendarLabel(original), text);
        assert.equal(calendarError(original), "");
        const same = await edit(original, (form) =>
            form.chooseFrequency(rule.frequency),
        );
        assert.equal(same, undefined);
    }
    assert.match(calendarError({ frequency: "WEEKLY", weekdays: [] }), /星期/);
    const html = await renderToString(
        h(Picker, { disabled: false, interval: 180 }),
    );
    assert.match(html, /每 180 分钟/);
    assert.doesNotMatch(html, /每隔 3 小时/);
});

test("固定间隔按整除单位回显，拒绝空值、小数、非正数和超范围分钟数", async () => {
    for (const [minutes, count, label] of [
        [1, 1, "分钟"],
        [90, 90, "分钟"],
        [180, 3, "小时"],
        [300, 5, "小时"],
        [2880, 2, "天"],
    ]) {
        const modelValue = { ...interval, intervalMinutes: minutes };
        assert.equal(calendarError(modelValue), "");
        assert.equal(intervalUnit(minutes).minutes * count, minutes);
        assert.equal(calendarLabel(modelValue), `每隔 ${count} ${label}`);
        const html = await renderToString(
            h(Picker, { disabled: false, modelValue }),
        );
        assert.ok(html.includes(calendarLabel(modelValue)));
        assert.match(
            html,
            new RegExp(`aria-label="间隔数值"[^>]*value="${count}"`),
        );
    }
    for (const minutes of [null, undefined, 0, -1, 1.5, 2147483648]) {
        assert.ok(calendarError({ ...interval, intervalMinutes: minutes }));
    }
    assert.equal(
        calendarError({ ...interval, intervalMinutes: 2147483647 }),
        "",
    );
    const invalid = await edit(interval, (form) =>
        form.changeAmount({ target: { valueAsNumber: 1.5 } }),
    );
    assert.ok(calendarError(invalid));
});

test("从日历切换到固定间隔，修改数值、单位、时区并切回日历", async () => {
    const saved = {
        ...defaultCalendar(),
        cron: "0 0 9 * * *",
        nextCheckAt: nextAt,
    };
    const first = await edit(saved, (form) => form.chooseFrequency("INTERVAL"));
    assert.deepEqual(first, interval);
    const twoHours = await edit({ ...first, nextCheckAt: nextAt }, (form) =>
        form.changeAmount({ target: { valueAsNumber: 2 } }),
    );
    assert.equal(twoHours.intervalMinutes, 120);
    assert.equal(twoHours.nextCheckAt, null);
    const twoDays = await edit(twoHours, (form) =>
        form.changeUnit({ target: { value: "1440" } }),
    );
    assert.equal(twoDays.intervalMinutes, 2880);
    const utc = await edit(twoDays, (form) =>
        form.chooseZone({ target: { value: "UTC" } }),
    );
    assert.equal(utc.zone, "UTC");
    assert.equal(utc.intervalMinutes, 2880);
    const daily = await edit(utc, (form) => form.chooseFrequency("DAILY"));
    assert.equal(daily.zone, "UTC");
    assert.equal(daily.intervalMinutes, undefined);
    assert.equal(calendarLabel(daily), "每天 09:00");
});

test("默认入口可以改用平台调度，额外定时入口独立保留计划", async () => {
    const platform = await edit(interval, (form) => form.usePlatform());
    assert.deepEqual(platform, { frequency: "PLATFORM" });
    assert.equal(calendarLabel(platform, 180), "跟随平台调度");
    const html = await renderToString(
        h(Entry, {
            modelValue: {
                id: "extra",
                name: "独立入口",
                enabled: true,
                mode: "CRON",
                roots: ["source"],
                newVersionOnly: true,
                calendar: interval,
                nextAt,
            },
            roots: [{ id: "source", title: "源码" }],
            workspace: false,
            projectId: "demo",
            disabled: false,
        }),
    );
    assert.match(html, /每隔 3 小时/);
    assert.doesNotMatch(html, /改用平台调度/);
});

// 服务端渲染不执行 onMounted，主动读取一次预览，验证接口请求和展示结果。
function renderPreview(props) {
    const panel = {
        ...Preview,
        async setup(props, context) {
            const state = Preview.setup(props, context);
            await state.loadPreview(
                state.rule.value,
                new AbortController().signal,
            );
            return state;
        },
    };
    return renderToString(h(panel, props));
}

test("预览携带入口已有触发时间，按所选时区显示三次结果，不修改计划", async (t) => {
    const times = [0, 3, 6].map((hours) => nextAt + hours * 3600000);
    t.mock.method(globalThis, "fetch", async (path, options) => {
        if (path === "/api/public/csrf") {
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        }
        assert.equal(path, "/api/admin/upstream/projects/schedule-preview");
        assert.equal(options.method, "POST");
        assert.equal(options.headers.get("X-CSRF"), "test");
        assert.deepEqual(JSON.parse(options.body), {
            ...interval,
            nextCheckAt: nextAt,
        });
        return Response.json({ data: times });
    });
    const html = await renderPreview({ calendar: interval, nextAt });
    assert.equal(html.match(/<time /g)?.length, 3);
    assert.match(html, /23:20:00.*02:20:00.*05:20:00/s);
    assert.equal(interval.nextCheckAt, undefined);
});

test("跟随平台时读取全局调度状态，停用时明确提示且不显示下次触发", async (t) => {
    let enabled = true;
    t.mock.method(globalThis, "fetch", async (path, options) => {
        assert.equal(path, "/api/admin/upstream/projects/schedule-status");
        assert.equal(options.method ?? "GET", "GET");
        return Response.json({
            data: {
                enabled,
                zone: "UTC",
                cron: enabled ? "0 20 */3 * * *" : null,
                nextCheckAt: enabled ? nextAt : null,
            },
        });
    });
    const active = await renderPreview({ calendar: null });
    assert.ok(active.includes("0 20 */3 * * *"));
    assert.match(active, /15:20:00/);
    enabled = false;
    const inactive = await renderPreview({
        calendar: { frequency: "PLATFORM" },
    });
    assert.match(inactive, /已停用/);
    assert.doesNotMatch(inactive, /<time /);
});

test("平台状态读取失败时显示服务端提示，不把请求失败误报为停用", async (t) => {
    t.mock.method(globalThis, "fetch", async () =>
        Response.json({ msg: "调度状态暂时不可用" }, { status: 503 }),
    );
    const html = await renderPreview({ calendar: null });
    assert.match(html, /调度状态暂时不可用/);
    assert.doesNotMatch(html, /已停用|<time /);
});

function renderHistory(items, props = {}) {
    const panel = {
        ...History,
        setup(props, context) {
            const state = History.setup(props, context);
            state.data.value = {
                items,
                total: items.length,
                page: 1,
                pageSize: 20,
            };
            return state;
        },
    };
    return renderToString(h(panel, props));
}

test("检查跳过后原运行仍可失败，检查结果和原运行状态独立显示", async () => {
    const check = {
        id: "check",
        projectId: "demo",
        checkedAt: nextAt,
        outcome: "SKIPPED",
        detail: "该标签已有运行中或成功的记录，跳过本次构建。",
        runId: "12345678-abc",
    };
    for (const runState of ["RUNNING", "FAILED"]) {
        const html = await renderHistory([{ ...check, runState }]);
        assert.match(html, /检查结果（当时）.*关联运行（当前）/s);
        assert.match(html, /本次未新建运行.*最近刷新时的状态/s);
        assert.match(
            html,
            /data-result="SKIPPED"[^>]*>跳过.*该标签已有运行中/s,
        );
        assert.ok(html.includes('data-state="' + runState + '"'));
        assert.match(html, /原运行 #12345678.*查看原运行/s);
        assert.doesNotMatch(html, /data-result="FAILED"/);
    }
});

test("补查结果不覆盖原检查失败原因，也不将补查入队误标为原记录的运行", async () => {
    const failed = {
        outcome: "FAILED",
        detail: "上游连接超时",
        checkedAt: nextAt,
    };
    const html = await renderHistory(
        [
            { ...failed, id: "a", retryOutcome: "STARTED" },
            { ...failed, id: "b", retryAttempt: 2, retryAt: nextAt + 60000 },
        ],
        { projectId: "demo" },
    );
    assert.equal(html.match(/data-result="FAILED"/g)?.length, 2);
    assert.match(html, /检查或入队失败.*上游连接超时.*补查已入队/s);
    assert.match(html, /等待第 2 次补查/);
    assert.doesNotMatch(html, /run-badge|流程跟踪|查看原运行/);
});
