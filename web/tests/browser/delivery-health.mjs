import assert from "node:assert/strict";
import { createRequire } from "node:module";
import { resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { build } from "vite";

const require = createRequire(import.meta.url);
const { chromium } = require(
    process.env.PLAYWRIGHT_DIR
        ? resolve(process.env.PLAYWRIGHT_DIR)
        : "playwright",
);
const { output } = await build({
    root: fileURLToPath(new URL("../../", import.meta.url)),
    logLevel: "error",
    build: { write: false },
});
const files = new Map(output.map((f) => ["/" + f.fileName, f]));
const origin = "https://workspace.invalid";
const monitor = "/api/admin/platform/monitor";
const endpoint = monitor + "/delivery";
const project = "11111111-2222-3333-4444-555555555555";
const run = "66666666-7777-8888-9999-000000000000";
const token = "a".repeat(64);
const name = "示例-" + "project".repeat(10);
const observedAt = 1740800000000;
const hold = {
    name,
    project,
    token,
    reason: "COMMIT_CHANGED",
    previousRef: "v1",
    previousSha: "c".repeat(40),
    currentRef: "v1",
    currentSha: "d".repeat(40),
    observedAt,
};
const row = {
    id: project,
    name,
    scheduled: true,
    adapts: true,
    checks: 3,
    retried: 2,
    recovered: 1,
    automaticChecks: 2,
    automaticRecovered: 1,
    approvals: 1,
    releaseMillis: 3000,
    unresolved: 1,
    pending: 0,
    outcome: "FAILED",
    lastChecked: observedAt,
    lastGood: observedAt - 60000,
    runs: 2,
    succeeded: 1,
    failed: 1,
    published: 1,
    buildFailures: 1,
};
const problem = { project, name, entry: "定时", reason: "连接暂时失败" };
const snapshot = {
    since: observedAt,
    capturedAt: observedAt + 180000,
    revision: "1".repeat(40),
    jarSha256: "e".repeat(64),
    projects: [row],
    versions: [
        {
            project,
            name,
            status: "WITHDRAWN",
            currentRef: "release-v3",
            highestRef: "release-v4",
            publishedVersion: "4.0-10008",
            checkedAt: observedAt,
            reason: "上游最高版本已撤回，保留当前发布记录。",
        },
        {
            project: "library-b",
            name: "工具库",
            status: "REVIEW",
            currentRef: "release/" + "longtag".repeat(14),
            highestRef: null,
            publishedVersion: null,
            checkedAt: null,
            reason: "同一标签移动到其他提交，请复核。",
        },
    ],
    holds: [hold],
    alerts: [
        { ...problem, firstAt: observedAt, lastAt: observedAt, occurrences: 2 },
    ],
    incidents: [
        {
            ...problem,
            run,
            state: "FAILED",
            outcome: "STARTED",
            checkedAt: observedAt,
            attempts: 2,
            approvals: 1,
        },
    ],
    pools: [
        {
            name: "test",
            lastSeen: observedAt,
            mode: "AUTO",
            revision: "2".repeat(40),
            manifest: "f".repeat(64),
        },
    ],
};
const emptyPage = { items: [], total: 0, page: 1, pageSize: 20 };
const fixtures = new Map([
    ["/api/admin/packages/page", emptyPage],
    ["/api/admin/upstream/projects/schedules/page", emptyPage],
    ["/api/admin/sources/configurations/page", emptyPage],
    ["/api/account/project-space", []],
    [monitor, { intervalSeconds: 60, samples: [] }],
    ["/api/public/csrf", { headerName: "X-CSRF-Token", token: "fixture" }],
]);

async function verify(browser, width) {
    const mobile = width < 760;
    const context = await browser.newContext({
        viewport: { width, height: 795 },
        hasTouch: mobile,
        isMobile: mobile,
        serviceWorkers: "block",
    });
    const page = await context.newPage();
    page.setDefaultTimeout(5000);
    let administrator = true;
    let reads = 0,
        reviews = 0,
        failure = 0,
        denyReview = false;
    const unexpected = [];
    page.on("pageerror", (e) => unexpected.push(e.message));
    await context.route("**/*", (route) => {
        const request = route.request();
        const url = new URL(request.url());
        const path = url.pathname;
        const get = request.method() === "GET";
        const send = (data) => route.fulfill({ json: { data } });
        if (url.origin !== origin) {
            unexpected.push("外部请求");
            return route.abort();
        }
        const asset = files.get(path === "/" ? "/index.html" : path);
        if (asset)
            return route.fulfill({
                contentType:
                    asset.type === "chunk"
                        ? "text/javascript"
                        : path.endsWith(".css")
                          ? "text/css"
                          : "text/html; charset=utf-8",
                body: asset.type === "chunk" ? asset.code : asset.source,
            });
        if (path === "/favicon.ico") return route.fulfill({ status: 204 });
        if (get && path === "/api/account/me")
            return send({ username: "tester", administrator });
        if (get && administrator && path === endpoint) {
            reads++;
            if (failure)
                return route.fulfill({
                    status: failure,
                    json: {
                        msg:
                            failure === 403
                                ? "管理权限已撤销"
                                : "服务暂时不可用",
                    },
                });
            return send({
                snapshot: reviews < 2 ? snapshot : { ...snapshot, holds: [] },
            });
        }
        if (
            administrator &&
            path === endpoint + "/" + project + "/review/" + token &&
            request.method() === "POST" &&
            request.headers()["x-csrf-token"] === "fixture"
        ) {
            if (denyReview)
                return route.fulfill({
                    status: 401,
                    json: { msg: "登录已失效" },
                });
            return send(++reviews === 2);
        }
        if (get && fixtures.has(path)) return send(fixtures.get(path));
        unexpected.push(request.method() + " " + path);
        return route.fulfill({ status: 404 });
    });
    const visit = (section) =>
        page.goto(origin + "/?section=" + section + "#admin");
    const click = (target) => (mobile ? target.tap() : target.click());
    const panel = page.getByRole("region", { name: "交付健康" });
    const button = (name, root = page) =>
        root.getByRole("button", { name, exact: true });
    const refresh = () =>
        click(
            button(
                "刷新状态",
                page.getByRole("region", { name: "平台服务器监控" }),
            ),
        );
    const noOverflow = async () =>
        assert.ok(
            await page.evaluate(
                () => document.documentElement.scrollWidth <= innerWidth,
            ),
        );
    const review = button("核对变更", panel);
    const dialog = page.getByRole("dialog", { name: "确认上游变更" });
    try {
        await visit("packages");
        if (mobile) await click(button("展开菜单"));
        const search = page.getByRole("searchbox", { name: "搜索菜单" });
        await search.fill("交付健康");
        await click(button("平台服务器监控"));
        await review.waitFor();
        assert.equal(reads, 1);
        assert.match(await panel.innerText(), /同一引用指向新提交/);
        assert.match(await panel.innerText(), /自动补查恢复\s*1 \/ 2（50%）/);
        assert.match(await panel.innerText(), /自首次异常已过 3 分钟/);
        assert.match(await panel.innerText(), /待处理的检查异常 · 1 组/);
        const cells = panel.locator(".table-wrap tbody td");
        assert.equal(
            await cells.nth(3).innerText(),
            "3 / 2 / 1\n自动补查恢复 1 / 2（50%）",
        );
        assert.equal(await cells.last().innerText(), "3 秒");
        const versions = panel.getByRole("table", { name: "项目版本对照" });
        const rows = versions.locator("tbody tr");
        assert.equal(await rows.count(), 2);
        assert.deepEqual(
            await rows.first().locator("td[data-label]").allTextContents(),
            ["release-v3", "release-v4", "4.0-10008"],
        );
        assert.match(
            await rows.first().innerText(),
            /上游撤版.*保留当前发布记录/s,
        );
        assert.match(
            await rows.last().innerText(),
            /未检查.*待复核.*同一标签移动/s,
        );
        assert.ok(
            await versions.evaluate((table) => {
                const wrap = table.parentElement;
                return (
                    wrap.scrollWidth <= wrap.clientWidth + 1 &&
                    table.getBoundingClientRect().right <= innerWidth + 1
                );
            }),
        );
        if (mobile)
            assert.equal(
                await rows
                    .first()
                    .locator("td")
                    .first()
                    .evaluate((el) => getComputedStyle(el, "::before").content),
                '"当前上游"',
            );
        const toggleVersions = panel
            .locator("summary")
            .filter({ hasText: "项目版本对照" });
        await click(toggleVersions);
        await versions.waitFor({ state: "hidden" });
        await click(toggleVersions);
        await versions.waitFor();
        await click(panel.locator("summary").filter({ hasText: "运行版本" }));
        await panel.getByText("检测到修订不一致").waitFor();
        await panel.getByText(snapshot.pools[0].manifest).waitFor();
        await click(
            panel
                .locator("summary")
                .filter({ hasText: "异常、补查和触发记录" }),
        );
        assert.equal(
            await panel
                .getByRole("link", { name: "运行失败" })
                .getAttribute("href"),
            "?project=" + project + "&run=" + run + "#admin",
        );
        const schedule = panel.getByRole("link", {
            name: "核对来源和入口后补查",
        });
        for (const link of [
            schedule,
            panel.getByRole("link", { name: "查看定时检查" }),
        ])
            assert.equal(
                await link.getAttribute("href"),
                "?section=schedules#admin",
            );
        await noOverflow();
        await click(review);
        await dialog.waitFor();
        assert.ok((await dialog.innerText()).includes(hold.currentSha));
        assert.ok(
            await dialog.evaluate(
                (el) =>
                    el.scrollWidth <= el.clientWidth &&
                    el.getBoundingClientRect().right <= innerWidth,
            ),
        );
        await click(button("取消", dialog));
        await dialog.waitFor({ state: "hidden" });
        assert.equal(reviews, 0);
        // 用户切回页面时会自动刷新。撤权后关闭本次确认，清空旧数据。
        await click(review);
        await dialog.waitFor();
        failure = 403;
        await page.evaluate(() =>
            document.dispatchEvent(new Event("visibilitychange")),
        );
        await panel.getByText(/管理权限已撤销/).waitFor();
        await dialog.waitFor({ state: "hidden" });
        assert.equal(await versions.count(), 0);
        assert.equal(await cells.count(), 0);
        assert.equal(reviews, 0);
        failure = 0;
        await refresh();
        await review.waitFor();
        denyReview = true;
        await click(review);
        await click(button("确认已核对", dialog));
        await panel.getByText(/登录已失效/).waitFor();
        assert.equal(await cells.count(), 0);
        assert.equal(await review.count(), 0);
        denyReview = false;
        await refresh();
        await review.waitFor();
        await click(review);
        await click(button("确认已核对", dialog));
        const alert = panel.getByRole("alert");
        await alert.getByText(/候选已变化/).waitFor();
        assert.ok(await review.isDisabled());
        await refresh();
        await alert.waitFor({ state: "hidden" });
        await click(review);
        await click(button("确认已核对", dialog));
        await panel.getByText("已确认变更，等待下次检查。").waitFor();
        await review.waitFor({ state: "hidden" });
        assert.equal(reviews, 2);
        failure = 503;
        await refresh();
        await alert.getByText(/下方为上次读取结果/).waitFor();
        assert.equal(await cells.count(), 10);
        assert.equal(await rows.count(), 2);
        failure = 0;
        await refresh();
        await alert.waitFor({ state: "hidden" });
        failure = 403;
        await refresh();
        await alert.getByText(/管理权限已撤销/).waitFor();
        assert.equal(await cells.count(), 0);
        assert.equal(await panel.getByRole("status").count(), 0);
        failure = 0;
        await refresh();
        await click(schedule);
        await page
            .getByRole("heading", { level: 1, name: "调度任务" })
            .waitFor();
        const before = reads;
        administrator = false;
        await visit("platform-monitor");
        await page
            .getByRole("heading", { level: 1, name: "项目空间" })
            .waitFor();
        assert.equal(await panel.count(), 0);
        assert.equal(await search.count(), 0);
        assert.equal(reads, before);
        assert.deepEqual(unexpected, []);
        console.log("交付健康验证通过 · " + width + "px");
    } catch (error) {
        console.error({ width, reads, reviews, unexpected });
        throw error;
    } finally {
        await context.close();
    }
}
const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH,
});
try {
    for (const width of [1280, 900, 360]) await verify(browser, width);
} finally {
    await browser.close();
}
