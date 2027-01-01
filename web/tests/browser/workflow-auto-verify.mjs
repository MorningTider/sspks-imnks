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
const [{ output }] = await build({
    root,
    configFile: false,
    plugins: [vue()],
    logLevel: "error",
    build: {
        write: false,
        lib: {
            entry: resolve(root, "src/pages/AdminWorkflowPage.vue"),
            name: "WorkflowEditor",
            formats: ["iife"],
        },
        rollupOptions: {
            external: ["vue"],
            output: { globals: { vue: "Vue" }, inlineDynamicImports: true },
        },
    },
});

async function mount(page) {
    await page.route("**/*", (route) => route.abort());
    await page.setContent(`<!doctype html>
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <div class="admin-shell" style="display:block"><main id="app"></main></div>`);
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
        const projects = "/api/admin/upstream/projects";
        const flow = projects + "/example/workflow";
        const project = {
            id: "example",
            name: "地址验证",
            repository: "https://github.com/team/sample",
            source: "BRANCH",
        };
        const definition = {
            revision: "new",
            scheduled: false,
            steps: [
                {
                    id: "source",
                    name: "获取源码",
                    kind: "RESOURCE",
                    value: "GIT",
                    after: [],
                },
                {
                    id: "run",
                    name: "自动构建与运行验证",
                    kind: "BUILD_SPK",
                    value: "managed",
                    after: ["source"],
                },
            ],
        };
        const run = {
            ...definition,
            id: "queued",
            state: "QUEUED",
            createdAt: Date.now(),
            nodes: [],
            nextStep: 0,
        };
        window.submissions = [];
        window.fetch = async (url, options = {}) => {
            const ok = (data) => Response.json({ data });
            if (url === "/api/public/csrf")
                return ok({ headerName: "X-Test", token: "csrf" });
            if (
                url === projects + "/auto-verify" &&
                options.method === "POST"
            ) {
                window.submissions.push(JSON.parse(options.body));
                return ok({ projectId: project.id, run });
            }
            if (url === flow + "/runs" && options.method === "POST") {
                window.submissions.push("rerun");
                return ok({ ...run, id: "new-run" });
            }
            if (url === flow) return ok(definition);
            if (
                url.startsWith(flow + "/runs/page") ||
                url.startsWith(projects + "/page")
            )
                return ok({ items: [], page: 1, pageSize: 20, total: 0 });
            if (url.startsWith(flow + "/runs/")) return ok(run);
            if (url === projects) return ok([project]);
            if (url === "/api/admin/builds/projects/example/pipelines")
                return ok([
                    {
                        id: "managed",
                        template: "auto-verify",
                        approvedBy: "operator",
                    },
                ]);
            if (url.startsWith("/api/admin/upstream/workflow-node-"))
                return ok([]);
            throw new Error("未预期的请求 " + url);
        };
        Vue.createApp(WorkflowEditor).mount("#app");
    });
}

async function exercise(page, touch) {
    page.setDefaultTimeout(4000);
    const errors = [];
    page.on("pageerror", (e) => errors.push(e.message));
    await mount(page);
    const button = (name) => page.getByRole("button", { name, exact: true });
    const activate = (target) => (touch ? target.tap() : target.press("Enter"));
    const open = button("新建自动验证流水线");
    await activate(open);
    const dialog = page.getByRole("dialog", { name: "新建自动验证流水线" });
    const url = dialog.getByLabel("公开 GitHub 仓库地址");
    const submit = button("创建并运行自动验证");
    await url.fill("https://github.com/team/sample?query=yes");
    assert.ok(await submit.isDisabled());
    assert.ok(await dialog.getByRole("alert").isVisible());
    await activate(dialog.getByRole("button", { name: "关闭" }));
    await dialog.waitFor({ state: "hidden" });
    await activate(open);
    assert.equal(await url.inputValue(), "");
    await url.fill("https://github.com/team/sample");
    assert.ok(
        await dialog.evaluate((el) => el.scrollWidth <= el.clientWidth + 1),
    );
    await activate(submit);
    await button("刷新运行").waitFor();
    await activate(button("返回编辑"));
    const graph = page.locator(".workflow-canvas");
    const build = graph.getByRole("button", { name: /自动构建与运行验证.*仅隔离运行/ });
    await activate(build);
    await page.getByText("自动验证配方 · 只读").waitFor();
    assert.equal(await button("展开构建与测试").count(), 0);
    assert.equal(await button("创建并运行自动验证").count(), 0);
    assert.ok(
        await page.evaluate(
            () => document.documentElement.scrollWidth <= window.innerWidth + 1,
        ),
    );
    await activate(button("运行流水线"));
    await button("刷新运行").waitFor();
    assert.deepEqual(await page.evaluate(() => window.submissions), [
        { repository: "https://github.com/team/sample" },
        "rerun",
    ]);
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
        await exercise(page, touch);
        await page.close();
        console.log("自动验证流水线交互通过 · " + width + "px");
    }
} finally {
    await browser.close();
}
