import assert from "node:assert/strict";
import { createRequire } from "node:module";
import { resolve } from "node:path";
import { fileURLToPath } from "node:url";
import vue from "@vitejs/plugin-vue";
import { build } from "vite";
import defaults from "../../../worker/sspks/config/toolchains.json" with { type: "json" };

const require = createRequire(import.meta.url);
const { chromium } = require(
    process.env.PLAYWRIGHT_DIR
        ? resolve(process.env.PLAYWRIGHT_DIR)
        : "playwright",
);
const root = fileURLToPath(new URL("../../", import.meta.url));
const entry = resolve(root, "tests/browser/test-languages.js");
const [{ output }] = await build({
    root,
    configFile: false,
    plugins: [
        vue(),
        {
            name: "language-rules",
            enforce: "pre",
            resolveId(id) {
                if (id === entry) return entry;
            },
            load(id) {
                if (id === entry)
                    return [
                        'import Panel from "/src/components/LanguageRulesPanel.vue";',
                        'import Confirm from "/src/components/AdminConfirmDialog.vue";',
                        'import PopupMenu from "/src/components/PlatformSelectMenu.vue";',
                        "export default {Panel,Confirm,PopupMenu};",
                    ].join("\n");
            },
        },
    ],
    logLevel: "error",
    build: {
        write: false,
        lib: { entry, name: "LanguageRules", formats: ["iife"] },
        rollupOptions: {
            external: ["vue"],
            output: { globals: { vue: "Vue" } },
        },
    },
});

const initial = {
    template: "go",
    enabled: true,
    markers: [["go.mod", "go.sum"]],
    constraint: ">=1",
    preset: "",
};

async function mount(page) {
    await page.route("**/*", (route) => route.abort());
    await page.setContent(`<!doctype html>
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <div id="app"><div class="admin-shell" style="display:block">
        <main><panel @preview="preview" @presets="presets"></panel></main></div>
        <confirm></confirm><popup-menu></popup-menu></div>`);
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
    await page.evaluate(
        ({ defaults, initial }) => {
            const data = {
                defaults,
                revision: 3,
                rules: [initial],
                presets: ["gcc-build", "crystal-build"],
            };
            window.attempts = [];
            window.fetch = async (url, options = {}) => {
                const ok = (data) => Response.json({ data });
                if (url === "/api/public/csrf")
                    return ok({ headerName: "X-Test", token: "csrf" });
                if (url !== "/api/admin/toolchains/languages")
                    throw new Error("unexpected request " + url);
                if (options.method === "PUT") {
                    const change = JSON.parse(options.body);
                    window.attempts.push(change);
                    if (window.failNext) {
                        window.failNext = false;
                        return Response.json(
                            { msg: "预设与工具不匹配" },
                            { status: 400 },
                        );
                    }
                    data.revision++;
                    data.rules = change.rules;
                }
                return ok(data);
            };
            window.testNavigation = [];
            Vue.createApp({
                components: LanguageRules,
                methods: {
                    preview(template) {
                        window.testNavigation.push(template);
                    },
                    presets() {
                        window.testNavigation.push("presets");
                    },
                },
            }).mount("#app");
        },
        { defaults, initial },
    );
}

async function exercise(page, width, touch) {
    const errors = [];
    page.on("pageerror", (error) => errors.push(error.message));
    page.setDefaultTimeout(4000);
    await mount(page);
    const click = (el) => (touch ? el.tap() : el.click());
    const shot = async (name, fullPage = false) => {
        if (process.env.SCREENSHOT_DIR) {
            // 等待触屏点击高亮淡出，仅用于可选的截图。
            if (touch) await page.waitForTimeout(300);
            await page.screenshot({
                path: resolve(
                    process.env.SCREENSHOT_DIR,
                    name + "-" + width + ".png",
                ),
                fullPage,
            });
        }
    };
    const writes = () => page.evaluate(() => window.attempts);
    const row = page.locator("tr").filter({ hasText: "CMakeLists.txt" });
    const edit = row.getByRole("button", { name: /调整规则/ });
    const dialog = page.locator("dialog:modal");
    const save = dialog.getByRole("button", { name: "保存规则" });
    const files = dialog.getByRole("textbox", { name: /标记文件/ });
    const add = dialog.getByRole("button", { name: "添加标记文件" });
    const remove = dialog.getByRole("button", { name: /移除标记文件/ });
    const groups = () =>
        files.evaluateAll((fields) => fields.map((f) => f.value));
    const constraint = dialog.getByRole("textbox", { name: /gcc\s*版本要求/ });
    const preset = dialog.getByRole("combobox", { name: /编译镜像预设/ });
    async function choosePreset(name) {
        await click(preset);
        const menu = dialog.locator("#platform-select-menu");
        await menu.waitFor();
        if (touch) {
            await click(menu.getByRole("option", { name }));
        } else {
            await preset.press(name[0]);
            await preset.press("Enter");
        }
        assert.equal(await preset.inputValue(), name);
    }
    async function checkModal() {
        await dialog.waitFor();
        assert.ok(
            await dialog.evaluate((el) => {
                const rect = el.getBoundingClientRect();
                return (
                    el.scrollWidth <= el.clientWidth &&
                    rect.left >= 0 &&
                    rect.right <= innerWidth &&
                    rect.top >= 0 &&
                    rect.bottom <= innerHeight
                );
            }),
            "弹窗应适应当前视口，不需要横向滚动",
        );
    }
    await edit.waitFor();
    assert.ok(
        await page.evaluate(
            () => document.documentElement.scrollWidth <= innerWidth,
        ),
    );
    await shot("list", true);
    const npm = page
        .locator("tr")
        .filter({ hasText: "npm-shrinkwrap.json" })
        .getByRole("button", { name: /调整规则/ });
    await click(npm);
    await checkModal();
    const npmGroups = [
        "package.json package-lock.json",
        "package.json npm-shrinkwrap.json",
    ];
    assert.deepEqual(await groups(), npmGroups);
    assert.equal(await dialog.locator("textarea").count(), 0);
    assert.ok(await save.isDisabled());
    await shot("markers");
    await click(add);
    assert.ok(
        await files.last().evaluate((el) => el === document.activeElement),
    );
    await files.last().fill("package.json *.lock");
    await files.last().press("Enter");
    await click(remove.nth(1));
    assert.deepEqual(await groups(), [npmGroups[0], "package.json *.lock"]);
    for (let i = 2; i < 8; i++) await click(add);
    assert.ok(await add.isDisabled());
    await files.last().evaluate((el) => {
        const clipboardData = new DataTransfer();
        clipboardData.setData("text/plain", "first.lock\r\nsecond.lock");
        el.dispatchEvent(
            new ClipboardEvent("paste", {
                clipboardData,
                cancelable: true,
                bubbles: true,
            }),
        );
    });
    await dialog
        .getByRole("alert")
        .filter({ hasText: /最多可添加 8 项/ })
        .waitFor();
    assert.deepEqual(await groups(), [
        npmGroups[0],
        "package.json *.lock",
        ...Array(6).fill(""),
    ]);
    await click(remove.last());
    assert.ok(await add.isEnabled());
    assert.equal(await dialog.getByRole("alert").count(), 0);
    await checkModal();
    await click(dialog.getByRole("button", { name: "取消" }));
    await click(npm);
    assert.deepEqual(await groups(), npmGroups);
    await click(dialog.getByRole("button", { name: "取消" }));
    assert.deepEqual(await writes(), []);
    const guide = page.locator("summary").filter({ hasText: "流水线" });
    await click(guide);
    await page.getByText(/自动选型并生成草稿/).waitFor();
    await click(page.getByRole("button", { name: "前往环境预设" }));
    await shot("guide");
    await click(guide);
    await edit.scrollIntoViewIfNeeded();
    const top = await page.evaluate(() => scrollY);
    await click(edit);
    await checkModal();
    assert.equal(await page.evaluate(() => scrollY), top);
    const details = await dialog.innerText();
    for (const name of ["预设必备", "gcc", "cmake", "按需匹配", "clang"])
        assert.ok(details.includes(name));
    assert.ok(await dialog.getByRole("checkbox", { name: /启用/ }).isChecked());
    await shot("editor");
    await constraint.fill(">=12");
    await page.keyboard.press("Escape");
    await dialog.waitFor({ state: "hidden" });
    assert.deepEqual(await writes(), []);
    assert.ok(await edit.evaluate((el) => el === document.activeElement));

    // 校验失败后保留输入，重试时保留原修订和并列的 go 规则。
    await click(edit);
    assert.equal(await constraint.inputValue(), "*");
    await files.fill("CMakeLists.txt CMakePresets.json");
    await click(add);
    await files.last().fill("*.cmake");
    await constraint.fill(">=13 <15");
    await choosePreset("gcc-build");
    await page.evaluate(() => {
        window.failNext = true;
    });
    await click(save);
    await dialog.getByRole("alert").waitFor();
    assert.equal(await constraint.inputValue(), ">=13 <15");
    assert.equal(await preset.inputValue(), "gcc-build");
    await click(save);
    await dialog.waitFor({ state: "hidden" });
    const cmake = {
        template: "cmake",
        enabled: true,
        markers: [["CMakeLists.txt", "CMakePresets.json"], ["*.cmake"]],
        constraint: ">=13 <15",
        preset: "gcc-build",
    };
    const change = { revision: 3, rules: [initial, cmake] };
    assert.deepEqual(await writes(), [change, change]);
    await click(edit);
    assert.deepEqual(await groups(), [
        "CMakeLists.txt CMakePresets.json",
        "*.cmake",
    ]);
    await click(dialog.getByRole("button", { name: "关闭" }));
    await dialog.waitFor({ state: "hidden" });

    // 扩展工具使用独立规则，不改写内置模板的工具清单。
    await click(page.getByRole("button", { name: "新增编译工具" }));
    await checkModal();
    await shot("custom");
    await dialog
        .getByRole("textbox", { name: /工具可执行文件/ })
        .fill("crystal");
    assert.equal(
        await dialog.getByRole("combobox", { name: /探测参数/ }).inputValue(),
        "long",
    );
    await choosePreset("crystal-build");
    await files.fill("shard.yml");
    await click(remove);
    assert.deepEqual(await groups(), [""]);
    await click(save);
    await dialog
        .getByRole("alert")
        .filter({ hasText: /请填写能识别/ })
        .waitFor();
    assert.equal((await writes()).length, 2);
    await files.fill("shard.yml shard.lock");
    await click(save);
    await dialog.waitFor({ state: "hidden" });
    const custom = {
        template: "custom:crystal:long",
        enabled: true,
        markers: [["shard.yml", "shard.lock"]],
        constraint: "*",
        preset: "crystal-build",
    };
    assert.deepEqual(await writes(), [
        change,
        change,
        { revision: 4, rules: [initial, cmake, custom] },
    ]);
    await shot("saved", true);
    await click(page.getByRole("button", { name: "去工具目录预览" }));
    assert.deepEqual(await page.evaluate(() => window.testNavigation), [
        "presets",
        custom.template,
    ]);

    // 恢复默认必须二次确认，取消不能改写并列规则。
    await click(edit);
    const reset = page.getByRole("button", { name: "恢复默认", exact: true });
    const confirm = page.getByRole("dialog", { name: /恢复.*cmake/ });
    await click(reset);
    await click(confirm.getByRole("button", { name: "取消" }));
    await confirm.waitFor({ state: "hidden" });
    assert.equal((await writes()).length, 3);
    await click(reset);
    await click(confirm.getByRole("button", { name: "恢复默认" }));
    await dialog.waitFor({ state: "hidden" });
    assert.deepEqual((await writes()).at(-1), {
        revision: 5,
        rules: [initial, custom],
    });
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
            hasTouch: touch,
            isMobile: touch,
        });
        await exercise(page, width, touch);
        await page.close();
        console.log("语言规则弹窗交互通过 · " + width + "px");
    }
} finally {
    await browser.close();
}
