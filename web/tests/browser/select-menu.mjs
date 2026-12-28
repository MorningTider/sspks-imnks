import assert from "node:assert/strict";
import { createRequire } from "node:module";
import { resolve } from "node:path";
import { fileURLToPath } from "node:url";
import vue from "@vitejs/plugin-vue";
import { build } from "vite";

const require = createRequire(import.meta.url);
const { chromium } = require(
    process.env.PLAYWRIGHT_DIR
        ? resolve(process.env.PLAYWRIGHT_DIR)
        : "playwright",
);
const root = fileURLToPath(new URL("../../", import.meta.url));

// 在内存中打包实际菜单，复用页面上的 Vue。无需启动开发服务或访问管理接口。
const [{ output }] = await build({
    root,
    configFile: false,
    plugins: [vue()],
    logLevel: "error",
    build: {
        write: false,
        lib: {
            entry: "src/components/PlatformSelectMenu.vue",
            name: "PlatformSelectMenu",
            formats: ["iife"],
        },
        rollupOptions: {
            external: ["vue"],
            output: { globals: { vue: "Vue" } },
        },
    },
});

async function check(page, width, touch) {
    const errors = [];
    page.on("pageerror", (error) => errors.push(error.message));
    page.setDefaultTimeout(3000);
    await page.setContent(`<!doctype html>
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <div id="app" class="admin-shell">
            <platform-select-menu></platform-select-menu>
            <main style="grid-column:-2/-1;max-width:260px">
                <label for="num">数字</label>
                <select id="num" v-model="n" @change="changes++">
                    <optgroup label="数字组">
                        <option v-for="i in size" :value="i" :disabled="i === 2">数字 {{i}}</option>
                    </optgroup>
                    <optgroup label="禁用组" disabled><option>停用</option></optgroup>
                    <option hidden>隐藏</option>
                </select>
                <label>布尔<select id="flag" v-model="flag">
                    <option :value="false">否</option><option :value="true">是</option>
                </select></label>
                <dialog style="position:fixed;inset:auto 4px 4px auto;margin:0;overflow:hidden;width:200px">
                    <select v-model="current">
                        <option v-for="i in 24" :value="i">{{i}} {{'长选项'.repeat(12)}}</option>
                    </select>
                </dialog>
            </main>
        </div>`);
    await page.addStyleTag({ path: resolve(root, "src/style.css") });
    await page.addStyleTag({
        content: output.find((f) => f.fileName.endsWith(".css")).source,
    });
    await page.addScriptTag({
        path: require.resolve("vue/dist/vue.global.prod.js"),
    });
    await page.addScriptTag({
        content: output.find((f) => f.type === "chunk").code,
    });
    await page.evaluate(() => {
        window.model = Vue.createApp({
            components: { PlatformSelectMenu },
            data: () => ({
                n: 1,
                size: 3,
                flag: false,
                current: 18,
                changes: 0,
            }),
        }).mount("#app");
        window.addEventListener("mousedown", (event) => {
            if (event.target.tagName === "SELECT")
                window.prevented = event.defaultPrevented;
        });
    });
    const click = (el) => (touch ? el.tap() : el.click());
    const num = page.locator("#num");
    const flag = page.locator("#flag");
    const menu = page.locator("#platform-select-menu");
    const options = menu.locator('[role="option"]');
    await click(num);
    await menu.waitFor();
    assert.ok(
        await page.evaluate(
            () => window.prevented && !document.querySelector("select:open"),
        ),
    );
    assert.equal(
        await menu.evaluate((el) => getComputedStyle(el).borderRadius),
        "10px",
    );
    assert.equal(await options.count(), 4);
    assert.equal(await menu.locator('[aria-disabled="true"]').count(), 2);
    await num.press("ArrowDown");
    await num.press("Enter");
    assert.deepEqual(
        await page.evaluate(() => [model.n, model.changes]),
        [3, 1],
    );
    await click(page.locator('label[for="num"]'));
    await menu.waitFor();
    // 程序更新 selectedIndex 不会触发 DOM 属性变更。单独核对更新后的勾选。
    await page.evaluate(() => {
        model.n = 1;
    });
    await menu
        .locator('[aria-selected="true"]')
        .filter({ hasText: "数字 1" })
        .waitFor();
    await page.evaluate(() => {
        model.size = 4;
    });
    await click(options.filter({ hasText: "数字 4" }));
    assert.equal(await page.evaluate(() => model.n), 4);
    await num.press("ArrowUp");
    await num.press("Tab");
    assert.ok(await flag.evaluate((el) => el === document.activeElement));
    assert.equal(await menu.count(), 0);
    await click(flag);
    await click(options.last());
    assert.equal(await page.evaluate(() => model.flag), true);
    await page.evaluate(() => document.querySelector("dialog").showModal());
    const control = page.locator("dialog select");
    await click(control);
    await menu.waitFor();
    const box = await menu.boundingBox();
    const anchor = await control.boundingBox();
    assert.ok(
        box.x >= 0 &&
            box.x + box.width <= width &&
            box.y >= 0 &&
            box.y + box.height <= anchor.y,
    );
    await control.press("Escape");
    assert.equal(await menu.count(), 0);
    assert.equal(await page.locator("dialog[open]").count(), 1);
    assert.deepEqual(errors, []);
}

const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH,
});
try {
    for (const width of [1280, 360]) {
        const touch = width === 360;
        const page = await browser.newPage({
            viewport: { width, height: 640 },
            hasTouch: touch,
            isMobile: touch,
        });
        await check(page, width, touch);
        await page.close();
        console.log(`单选菜单通过 · ${width}px`);
    }
} finally {
    await browser.close();
}
