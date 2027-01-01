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
const entry = resolve(root, "tests/browser/test-dependency-catalog.js");
const [{ output }] = await build({
    root,
    configFile: false,
    plugins: [
        vue(),
        {
            name: "dependency-catalog",
            enforce: "pre",
            resolveId(id) {
                if (id === entry) return entry;
            },
            load(id) {
                if (id === entry)
                    return [
                        'import Panel from "/src/components/DependencySourcesPanel.vue";',
                        'import Confirm from "/src/components/AdminConfirmDialog.vue";',
                        'import Menu from "/src/components/PlatformSelectMenu.vue";',
                        "export default {Panel, Confirm, Popup:Menu};",
                    ].join("\n");
            },
        },
    ],
    logLevel: "error",
    build: {
        write: false,
        lib: { entry, name: "DependencyPage", formats: ["iife"] },
        rollupOptions: {
            external: ["vue"],
            output: { globals: { vue: "Vue" } },
        },
    },
});
async function exercise(page, touch) {
    const errors = [];
    page.on("pageerror", (e) => errors.push(e.message));
    page.setDefaultTimeout(4500);
    await page.setContent(`<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
        <div id="app" class="admin-shell" style="display:block"><main><panel v-if="shown"></panel></main><confirm></confirm><popup></popup></div>`);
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
        const endpoint = "/api/admin/platform/settings/dependency-sources";
        const fixture = {
            id: "npm-cn",
            ecosystem: "npm",
            kind: "DOMESTIC",
            base: "https://mirror.example/" + "directory".repeat(14),
            builtin: true,
            enabled: true,
            credential: false,
        };
        window.directory = {
            managed: true,
            revision: 0,
            catalog: "a",
            repositories: [fixture],
        };
        window.network = {
            managed: true,
            revision: 1,
            proxies: [],
            mirrors: [],
            registries: ["registry.example"],
        };
        const ecosystems = [
            {
                id: "npm",
                label: "Node.js",
                origin: "registry.npmjs.org",
                prefix: "",
            },
            {
                id: "python",
                label: "Python",
                origin: "files.pythonhosted.org",
                prefix: "",
            },
            {
                id: "nuget",
                label: "NuGet V3",
                origin: "api.nuget.org",
                prefix: "",
            },
            {
                id: "nuget-files",
                label: "NuGet 包文件",
                origin: "api.nuget.org",
                prefix: "/v3-flatcontainer",
            },
            {
                id: "tool-npm",
                label: "平台查询",
                origin: "registry.npmjs.org",
                prefix: "",
            },
        ];
        window.directory.format = 2;
        window.directory.repositories.push(
            ...ecosystems.map((entry) => ({
                ...fixture,
                ecosystem: entry.id,
                id: "@official",
                kind: "OFFICIAL",
                base: "https://" + entry.origin + entry.prefix,
            })),
        );
        const state = {
            revision: 0,
            groups: [],
            ecosystems,
            requiresReview: false,
        };
        window.attempts = [];
        window.timeouts = {};
        window.fetch = async (url, options = {}) => {
            const input = options.body && JSON.parse(options.body);
            const ok = (data) => Response.json({ data });
            if (url === "/api/public/csrf")
                return ok({ headerName: "X-CSRF", token: "fixture" });
            if (input) {
                if (options.headers.get("X-CSRF") !== "fixture")
                    throw Error("CSRF");
                window.attempts.push({ url, input });
            }
            if (url === "/api/admin/platform/settings/network/catalog") {
                if (input) window.network = { ...input, revision: 2 };
                return ok(window.network);
            }
            if (url === endpoint + "/catalog") {
                if (input) {
                    if (
                        input.revision !== window.directory.revision ||
                        input.policyRevision !== state.revision
                    )
                        return Response.json(
                            { errorCode: "0090192" },
                            { status: 409 },
                        );
                    if (
                        JSON.stringify(input.groups) !==
                        JSON.stringify(state.groups)
                    ) {
                        state.groups = input.groups;
                        ++state.revision;
                    }
                    window.directory = {
                        ...input,
                        revision: input.revision + 1,
                        catalog: String(input.revision + 1),
                    };
                }
                return ok({
                    ...window.directory,
                    policyRevision: state.revision,
                    groups: state.groups,
                });
            }
            if (url === endpoint) {
                if (input)
                    Object.assign(state, {
                        groups: input.groups,
                        revision: input.revision + 1,
                    });
                return ok({
                    ...state,
                    catalog: window.directory.catalog,
                    proxies: window.network.proxies.map((p) => p.id),
                    repositories: window.directory.repositories.filter(
                        (r) => r.enabled && r.id !== "@official",
                    ),
                    defaults: window.directory.repositories.filter(
                        (r) => r.enabled && r.id === "@official",
                    ),
                });
            }
            if (url.startsWith(endpoint + "/timeouts/")) {
                const current = window.timeouts[url] ?? {
                    revision: 0,
                    connectSeconds: 4,
                    fileSeconds: 15,
                };
                if (!input) return ok(current);
                if (input.revision !== current.revision)
                    return Response.json({}, { status: 409 });
                window.timeouts[url] = {
                    ...input,
                    revision: input.revision + 1,
                };
                return ok(window.timeouts[url]);
            }
            if (url === endpoint + "/verifications" && !input)
                return ok({
                    workers: ["demo-worker"],
                    jobs: window.probes ?? [],
                });
            if (url === endpoint + "/verifications/workers/demo-worker") {
                window.probes = [
                    {
                        ...input,
                        worker: "demo-worker",
                        id: "worker-job",
                        startedAt: Date.now(),
                        waiting: true,
                        report: null,
                    },
                ];
                return ok({ id: "worker-job", report: null });
            }
            if (url === endpoint + "/verifications")
                return ok({ id: "sample", report: null });
            if (url === endpoint + "/verifications/sample")
                return ok({
                    id: "sample",
                    report: {
                        ok: true,
                        result: "核验成功",
                        sha256: "a".repeat(64),
                        bytes: 4096,
                        sample: "sample.tar.gz",
                        elapsedMillis: 6,
                        status: 200,
                    },
                });
            if (url === endpoint + "/check")
                return ok({
                    target: "registry.example",
                    result: "可达",
                    status: 200,
                    attempts: 1,
                    elapsedMillis: 7,
                });
            throw Error("unexpected " + url);
        };
        window.shell = Vue.createApp({
            components: DependencyPage,
            data: () => ({ shown: true }),
        }).mount("#app");
    });
    const click = (el) => (touch ? el.tap() : el.click());
    const modal = page.getByRole("dialog", { name: "管理依赖源" });
    const button = (name, scope = page) =>
        scope.getByRole("button", { name, exact: true });
    const row = (id) => modal.locator(".entry").filter({ hasText: id });
    const checkFit = async () =>
        assert.deepEqual(
            await page.evaluate(() =>
                [
                    document.documentElement,
                    ...document.querySelectorAll(
                        "dialog[open],dialog[open] .entry",
                    ),
                ]
                    .filter((el) => el.scrollWidth > el.clientWidth + 1)
                    .map((el) => [
                        el.className,
                        el.clientWidth,
                        el.scrollWidth,
                    ]),
            ),
            [],
        );
    const timeoutDialog = page.getByRole("dialog", {
        name: "检测超时",
        exact: true,
    });
    await click(button("检测超时"));
    await timeoutDialog.getByLabel("连接超时（秒）").fill("10");
    const total = timeoutDialog.getByLabel("文件验证总时限（秒）");
    const saveTimeout = button("保存时限", timeoutDialog);
    await total.fill("301");
    assert.ok(await saveTimeout.isDisabled());
    await total.fill("7");
    assert.ok(await saveTimeout.isDisabled());
    await total.fill("240");
    await checkFit();
    await click(saveTimeout);
    await timeoutDialog.waitFor({ state: "hidden" });
    assert.deepEqual(await page.evaluate(() => window.attempts.at(-1).input), {
        revision: 0,
        connectSeconds: 10,
        fileSeconds: 240,
    });
    await click(button("检测超时"));
    assert.equal(await total.inputValue(), "240");
    await total.fill("180");
    await page.evaluate(() => Object.values(window.timeouts)[0].revision++);
    await click(saveTimeout);
    await timeoutDialog
        .getByRole("alert")
        .filter({ hasText: "其他管理员" })
        .waitFor();
    assert.ok(await saveTimeout.isDisabled());
    await click(button("重新加载", timeoutDialog));
    await click(button("放弃修改"));
    await page.waitForFunction(
        () =>
            document.querySelector("dialog[open] input[max='300']")?.value ===
            "240",
    );
    await click(button("关闭", timeoutDialog));
    await timeoutDialog.waitFor({ state: "hidden" });
    const open = button("管理依赖源");
    await click(open);
    await click(button("保存当前目录", modal));
    await modal.getByText(/已保存当前目录/).waitFor();
    await click(button("关闭", modal));
    await page.getByText(/已更新可用来源与代理/).waitFor();
    await click(button("编辑地址"));
    await modal.getByRole("textbox", { name: "HTTPS 基础地址" }).waitFor();
    assert.equal(
        await modal.getByRole("textbox", { name: "来源标识" }).inputValue(),
        "@official",
    );
    await modal
        .getByRole("textbox", { name: "HTTPS 基础地址" })
        .fill("https://default.example/changed");
    await click(button("保存依赖源", modal));
    await click(button("确认修改"));
    await row("默认源")
        .getByText(/default.example/)
        .waitFor();
    await checkFit();
    await click(button("关闭", modal));
    await page.getByText(/已更新可用来源与代理/).waitFor();
    await page
        .locator("main code")
        .filter({ hasText: "default.example" })
        .waitFor();
    await click(open);
    await row("npm-cn").waitFor();
    await checkFit();
    await click(button("停用", row("npm-cn")));
    await row("npm-cn").getByText("已停用").waitFor();
    await click(button("验证文件", row("npm-cn")));
    await row("npm-cn")
        .getByText(/核验成功/)
        .waitFor();
    await checkFit();
    await click(button("启用", row("npm-cn")));
    const category = modal.getByRole("combobox", { name: "语言与依赖类型" });
    await click(category);
    if (touch)
        await click(
            page
                .locator("#platform-select-menu")
                .getByRole("option", { name: /Python/ }),
        );
    else {
        await category.press("ArrowDown");
        await category.press("Enter");
    }
    assert.equal(await category.inputValue(), "python");
    await click(button("新增依赖源", modal));
    const id = modal.getByRole("textbox", { name: "来源标识" });
    const base = modal.getByRole("textbox", { name: "HTTPS 基础地址" });
    const save = button("保存依赖源", modal);
    await id.fill("wheel-test");
    await modal
        .getByRole("combobox", { name: "来源类型" })
        .selectOption("PRIVATE");
    await modal.getByLabel("使用 Worker 认证").check();
    await base.fill("https://packages.example?a=t");
    await click(save);
    await modal.getByRole("alert").filter({ hasText: "HTTPS" }).waitFor();
    await checkFit();
    await base.fill("https://packages.example/wheel");
    await click(save);
    await click(button("编辑", row("wheel-test")));
    await base.fill("https://packages.example/another");
    await click(save);
    await row("wheel-test")
        .getByText(/another/)
        .waitFor();
    await click(button("删除", row("wheel-test")));
    await click(button("确认删除"));
    await row("wheel-test").waitFor({ state: "hidden" });
    await category.selectOption("npm");
    await click(button("添加到出口草稿", row("npm-cn")));
    await modal.waitFor({ state: "hidden" });
    await page.getByText(/有未保存的修改/).waitFor();
    await click(open);
    assert.ok(await button("停用", row("npm-cn")).isDisabled());
    await click(button("新增依赖源", modal));
    await id.fill("secondary");
    await base.fill("https://backup.example");
    await page.evaluate(() => window.directory.revision++);
    await click(save);
    await modal.getByRole("alert").filter({ hasText: "其他管理员" }).waitFor();
    assert.equal(await id.inputValue(), "secondary");
    assert.ok(await save.isDisabled());
    await click(button("重新加载", modal));
    await click(button("放弃编辑"));
    await click(button("新增依赖源", modal));
    await id.fill("secondary");
    await base.fill("https://backup.example");
    await click(save);
    await click(button("添加到出口草稿", row("secondary")));
    const primary = page.getByRole("combobox", { name: "首选源" });
    await page.getByRole("combobox", { name: "备用源 1" }).waitFor();
    assert.equal(await primary.inputValue(), "npm-cn");
    await click(button("下移").first());
    await click(button("管理代理"));
    await page.waitForFunction(
        () => document.activeElement?.textContent?.trim() === "HTTP 代理",
    );
    await click(button("添加代理"));
    await page.getByLabel("代理标识").fill("corp");
    await page.getByLabel("代理地址").fill("http://gateway.example:3128");
    await click(button("保存仓库与代理"));
    await page
        .getByRole("combobox", { name: "代理", exact: true })
        .first()
        .selectOption("corp");
    assert.equal(await primary.inputValue(), "secondary");
    await click(button("检测出口"));
    await page
        .getByText(/HTTP 200/)
        .first()
        .waitFor();
    await click(button("验证文件"));
    await page
        .getByText(/核验成功/)
        .first()
        .waitFor();
    await checkFit();
    await click(button("保存全部生态"));
    await page.getByText(/已保存修订/).waitFor();
    assert.deepEqual(
        await page.evaluate(() => window.attempts.at(-1).input.groups),
        [
            {
                ecosystem: "npm",
                routes: [
                    { source: "secondary", proxy: "corp" },
                    { source: "npm-cn", proxy: "@inherit" },
                ],
            },
        ],
    );
    await click(page.getByText("指定 Worker 验证文件", { exact: true }));
    await page.getByLabel("执行实例").selectOption("demo-worker");
    await click(button("提交探测"));
    await page.getByText("等待指定 Worker 领取").waitFor();
    assert.equal(
        await page.evaluate(() => window.probes[0].source),
        "secondary",
    );
    await page.evaluate(() => {
        window.shell.shown = false;
    });
    await page.getByText("等待指定 Worker 领取").waitFor({ state: "detached" });
    await page.evaluate(() => {
        window.shell.shown = true;
    });
    await page.getByText("等待指定 Worker 领取").waitFor();
    assert.equal(
        await page.evaluate(
            () =>
                window.attempts.filter(({ url }) =>
                    url.endsWith("/workers/demo-worker"),
                ).length,
        ),
        1,
    );
    await page.evaluate(() =>
        Object.assign(window.probes[0], {
            waiting: false,
            report: {
                ok: true,
                result: "Worker 样本已验证",
                elapsedMillis: 300,
                bytes: 256,
            },
        }),
    );
    await click(button("刷新验证记录"));
    await page.getByText(/Worker 样本已验证/).waitFor();
    await checkFit();
    await click(button("编辑地址").last());
    await id.waitFor();
    assert.equal(await id.inputValue(), "npm-cn");
    assert.equal(await id.isEditable(), false);
    await base.fill("https://changed.example/npm");
    await click(save);
    await click(button("确认修改"));
    await row("npm-cn")
        .getByText(/changed.example/)
        .waitFor();
    await click(button("调整优先级", modal));
    await modal.waitFor({ state: "hidden" });
    await page.getByText(/使用上移、下移/).waitFor();
    await click(button("上移").last());
    await click(button("保存全部生态"));
    await page.getByText(/已保存修订/).waitFor();
    assert.equal(await primary.inputValue(), "npm-cn");
    await click(open);
    await click(button("停用", row("npm-cn")));
    await click(button("确认停用"));
    await row("npm-cn").getByText("已停用").waitFor();
    assert.deepEqual(
        await page.evaluate(
            () => window.attempts.at(-1).input.groups[0].routes,
        ),
        [{ source: "secondary", proxy: "corp" }],
    );
    await click(button("删除", row("npm-cn")));
    await click(button("确认删除"));
    await row("npm-cn").waitFor({ state: "hidden" });
    await click(button("停用", row("secondary")));
    await modal.getByRole("alert").filter({ hasText: "备用" }).waitFor();
    await click(button("编辑", row("默认源")));
    await base.fill("https://other.example/registry");
    await click(save);
    await row("默认源")
        .getByText(/other.example/)
        .waitFor();
    await click(button("删除", row("默认源")));
    await click(button("确认删除"));
    await click(button("重新添加默认源", modal));
    assert.equal(await base.inputValue(), "https://registry.npmjs.org");
    await click(save);
    await row("默认源（官方）").waitFor();
    await checkFit();
    await click(button("关闭", modal));
    await page.getByText(/已更新可用来源与代理/).waitFor();
    assert.equal(await primary.inputValue(), "secondary");
    const scope = page.getByRole("combobox", {
        name: "平台查询与 Worker 下载",
    });
    await scope.selectOption("nuget");
    await click(button("编辑地址"));
    await base.fill("https://other.example/nuget-v3");
    await click(save);
    await click(button("确认修改"));
    await row("默认源")
        .getByText(/nuget-v3/)
        .waitFor();
    await click(button("关闭", modal));
    await page
        .locator("main code")
        .filter({ hasText: /nuget-v3/ })
        .waitFor();
    await scope.selectOption("nuget-files");
    await page.getByText(/当前文件下载沿用 NuGet V3/).waitFor();
    assert.ok(await button("验证文件").isDisabled());
    const probe = page.locator(".probe > details");
    if (!(await probe.evaluate((el) => el.open)))
        await click(page.getByText("指定 Worker 验证文件", { exact: true }));
    await page.getByLabel("执行实例").selectOption("demo-worker");
    assert.ok(await button("提交探测").isDisabled());
    await page.getByText(/请到 NuGet V3 组探测/).waitFor();
    await click(button("添加出口"));
    assert.ok(await button("提交探测").isEnabled());
    await checkFit();
    await click(button("移除"));
    await scope.selectOption("npm");
    await page.evaluate(() => (window.directory.managed = false));
    await click(button("编辑地址"));
    await modal.getByText(/目录只读/).waitFor();
    assert.equal(await button("新增依赖源", modal).count(), 0);
    assert.equal(await button("编辑", modal).count(), 0);
    await page.keyboard.press("Escape");
    await modal.waitFor({ state: "hidden" });
    assert.ok(
        await button("编辑地址").evaluate(
            (el) => document.activeElement === el,
        ),
    );
    assert.deepEqual(errors, []);
}
const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH,
});
try {
    for (const width of [1280, 900, 360]) {
        const touch = width === 360;
        const page = await browser.newPage({
            viewport: { width, height: 720 },
            offline: true,
            hasTouch: touch,
            isMobile: touch,
        });
        await exercise(page, touch);
        await page.close();
        console.log("依赖源管理交互通过 · " + width + "px");
    }
} finally {
    await browser.close();
}
