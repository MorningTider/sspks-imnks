import test from "node:test";
import assert from "node:assert/strict";
import { plan, playwright, verify } from "../tools/verify_dsm_menu.mjs";

function fixture() {
    const now = Date.now();
    return {
        origin: "https://nas.example.invalid:5001",
        accountClass: "USER",
        device: {
            environment: "TEST",
            enabled: true,
            status: "ONLINE",
            id: "nas-1",
            host: "nas.example.invalid",
            lastSyncAt: now,
            snapshot: {
                packages: [
                    { packageId: "demo", version: "1.0-2", status: "RUNNING" },
                ],
            },
        },
        task: {
            id: "test-1",
            deviceId: "nas-1",
            host: "nas.example.invalid",
            artifactId: "file-1",
            packageId: "demo",
            completedAt: now - 100,
            version: "1.0-2",
            sha256: "a".repeat(64),
            state: "PASSED",
            checks: [{ item: "DSM 菜单注册", verdict: "PASS" }],
        },
        entry: {
            appId: "com.sspks.demo",
            title: "应用 A",
            menu: "#main",
            item: ".item",
            label: ".title",
            attribute: "data-app-id",
        },
    };
}

test("目标、时间、设备、版本、注册检查和环境必须一致", () => {
    for (const change of [
        (v) => (v.device.environment = "PRODUCTION"),
        (v) => (v.device.lastSyncAt -= 300001),
        (v) => (v.task.deviceId = "other"),
        (v) => (v.task.checks = []),
        (v) => (v.task.sha256 = "bad"),
        (v) => (v.device.snapshot.packages[0].version = "1.0-1"),
        (v) => (v.device.snapshot.packages[0].status = "STOPPED"),
        (v) => (v.origin = "https://other.invalid"),
        (v) => (v.origin += "?token=no"),
        (v) => (v.origin = v.origin.replace("https:", "http:")),
        (v) => (v.entry.label = "body"),
        (v) => (v.entry.attribute = "value"),
    ]) {
        const input = fixture();
        change(input);
        assert.throws(() => plan(input));
    }
});

test("离线浏览器核验同名、隐藏、遮挡、跨站、缺失标识和真实可见性", async () => {
    const { chromium } = await playwright();
    const browser = await chromium.launch({
        headless: true,
        executablePath: process.env.SSPKS_MENU_BROWSER,
    });
    try {
        const input = fixture();
        const page = await browser.newPage();
        await page.route("**/*", (route) =>
            route.fulfill({
                status: 200,
                contentType: "text/html",
                body: "<main></main>",
            }),
        );
        await page.goto(input.origin);
        const app =
            '<div class="item" data-app-id="com.sspks.demo"><span class="title">应用 A</span></div>';
        for (const [html, reason] of [
            [app, "MATCHED"],
            [app + app, "MULTIPLE_MATCHES"],
            [app.replace("demo", "other"), "APP_NOT_FOUND"],
            [app.replace("data-app-id", "data-wrong"), "NO_APP_ID"],
            [app.replace("应用 A", "错误"), "WRONG_TITLE"],
            [app.replace("<div", '<div style="opacity:0"'), "ENTRY_HIDDEN"],
            [app.replace("<span", "<span hidden"), "NO_VISIBLE_LABEL"],
            [
                app +
                    '<div style="position:fixed;inset:0;background:black"></div>',
                "LABEL_OBSCURED",
            ],
            ["", "NO_MENU_ITEMS"],
        ]) {
            await page.setContent(
                '<form><input value="private-test"></form><style>.item{min-height:32px}</style><main id="main">' +
                    html +
                    "<br></main>",
            );
            const result = await verify(page, input);
            assert.equal(result.reason, reason);
            assert.equal(result.verdict === "PASS", reason === "MATCHED");
            assert.equal(result.deviceId, input.task.deviceId);
            assert.equal(
                JSON.stringify(result).includes("private-test"),
                false,
            );
        }
        await page.goto("https://other.invalid");
        assert.equal((await verify(page, input)).reason, "WRONG_ORIGIN");
    } finally {
        await browser.close();
    }
});
