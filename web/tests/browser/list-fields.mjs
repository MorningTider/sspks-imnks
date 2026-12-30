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
const entry = resolve(root, "tests/browser/test-lists.js");
const [{ output }] = await build({
    root,
    configFile: false,
    logLevel: "error",
    plugins: [
        vue(),
        {
            name: "list-fields",
            enforce: "pre",
            resolveId(id) {
                if (id === entry) return entry;
            },
            load(id) {
                if (id === entry)
                    return `
                    import Recipe from "/src/components/RecipeInputFields.vue";
                    import Upgrade from "/src/components/UpgradePolicyFields.vue";
                    import Acceptance from "/src/components/AutoAcceptancePolicy.vue";
                    export default {Recipe, Upgrade, Acceptance};
                `;
            },
        },
    ],
    build: {
        write: false,
        lib: { entry, name: "Lists", formats: ["iife"] },
        rollupOptions: {
            external: ["vue"],
            output: { globals: { vue: "Vue" } },
        },
    },
});

async function mount(page) {
    await page.route("**/*", (route) => route.abort());
    await page.setContent(`<!doctype html>
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <div id="app" class="admin-shell" style="display:block"><main><form @submit.prevent>
        <fieldset :disabled="locked">
            <recipe v-model:executable="executable" v-model:parameters="parameters" v-model:files="files"></recipe>
        </fieldset>
        <upgrade v-model="policy"></upgrade>
        <acceptance v-model="acceptance" :providers="[]"></acceptance>
        </form></main></div>`);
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
        window.form = Vue.createApp({
            components: Lists,
            data: () => ({
                executable: "",
                parameters: "PORT=8080\r\nMODE=demo",
                files: "./config\nrw:./new=./old",
                locked: false,
                policy: {
                    paths: ["data"],
                    rules: {
                        checkPorts: [8080],
                        scriptBackup: {
                            archive: "backup.tar",
                            requiredEntries: ["data"],
                        },
                    },
                },
                acceptance: JSON.stringify({
                    entrypoint: ["bin/run", "--title"],
                }),
            }),
        }).mount("#app");
    });
}

async function exercise(page, touch) {
    const errors = [];
    page.on("pageerror", (e) => errors.push(e.message));
    page.setDefaultTimeout(4000);
    await mount(page);
    const click = (target) => (touch ? target.tap() : target.click());
    const group = (name) => page.getByRole("group", { name, exact: true });
    const add = (name) =>
        click(page.getByRole("button", { name: "添加" + name, exact: true }));
    const remove = (name, index) =>
        click(group(name).getByRole("button", { name: /移除/ }).nth(index));
    const inputs = (name) => group(name).getByRole("textbox");
    const values = (name) =>
        inputs(name).evaluateAll((els) => els.map((el) => el.value));

    await click(page.locator("summary").filter({ hasText: "Compose" }));
    const parameters = "Compose 公开参数";
    assert.deepEqual(await values(parameters), ["PORT=8080", "MODE=demo"]);
    await add(parameters);
    await inputs(parameters).last().fill("LABEL=demo=1");
    await remove(parameters, 1);
    assert.equal(
        await page.evaluate(() => form.parameters),
        "PORT=8080\nLABEL=demo=1",
    );
    await page.evaluate(() => {
        form.parameters = "HOST=localhost\nPORT=8081";
    });
    assert.deepEqual(await values(parameters), ["HOST=localhost", "PORT=8081"]);
    await page.evaluate(() => {
        form.locked = true;
    });
    assert.ok(await inputs(parameters).first().isDisabled());
    assert.equal(await group(parameters).locator("button:enabled").count(), 0);

    await click(
        page.locator("summary").filter({ hasText: "安装和升级前检查" }),
    );
    const ports = "必须空闲的 TCP 端口";
    await add(ports);
    await inputs(ports).last().fill("8081");
    await inputs(ports).last().blur();
    assert.deepEqual(
        await page.evaluate(() => form.policy.rules.checkPorts),
        [8080, 8081],
    );
    await remove(ports, 0);
    assert.deepEqual(
        await page.evaluate(() => form.policy.rules.checkPorts),
        [8081],
    );
    await inputs(ports).first().fill("8090，8091");
    await inputs(ports).first().blur();
    assert.deepEqual(await values(ports), ["8090", "8091"]);
    assert.deepEqual(
        await page.evaluate(() => form.policy.rules.checkPorts),
        [8090, 8091],
    );
    const required = "副本必含的顶层文件或目录";
    await remove(required, 0);
    assert.ok(
        await inputs(required).evaluate((el) => el.validity.valueMissing),
    );
    await inputs(required).evaluate((el) => {
        const clipboardData = new DataTransfer();
        clipboardData.setData("text/plain", "settings\r\ncache\n");
        el.dispatchEvent(
            new ClipboardEvent("paste", {
                clipboardData,
                cancelable: true,
                bubbles: true,
            }),
        );
    });
    assert.deepEqual(
        await page.evaluate(
            () => form.policy.rules.scriptBackup.requiredEntries,
        ),
        ["settings", "cache"],
    );
    assert.equal(await group(required).locator("input:invalid").count(), 0);

    await click(
        page.locator("summary").filter({ hasText: "运行环境与持久化" }),
    );
    const args = "启动程序和参数";
    await add(args);
    await page.keyboard.type("Example App ");
    await add(args);
    await page.keyboard.type("--verbose");
    assert.ok(
        await inputs(args)
            .last()
            .evaluate((el) => el === document.activeElement),
    );
    assert.deepEqual(
        await page.evaluate(() => JSON.parse(form.acceptance).entrypoint),
        ["bin/run", "--title", "Example App", "--verbose"],
    );
    const overflow = await page
        .locator(".line-list:visible")
        .evaluateAll((fields) =>
            fields
                .filter((el) => {
                    const box = el.getBoundingClientRect();
                    const body = el.querySelector(".list-body");
                    return (
                        box.left < 0 ||
                        box.right > innerWidth ||
                        body.scrollWidth > body.clientWidth
                    );
                })
                .map((el) => el.querySelector("span").innerText),
        );
    assert.deepEqual(overflow, []);
    assert.deepEqual(errors, []);
}

const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH,
});
try {
    for (const width of [1280, 360]) {
        const touch = width === 360;
        const page = await browser.newPage({
            viewport: { width, height: 780 },
            isMobile: touch,
            hasTouch: touch,
            offline: true,
        });
        await exercise(page, touch);
        await page.close();
        console.log("配方、升级与自动验收列表交互通过 · " + width + "px");
    }
} finally {
    await browser.close();
}
