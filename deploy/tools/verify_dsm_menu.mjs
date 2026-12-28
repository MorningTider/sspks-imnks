// 仅在隔离测试机人工登录后采集可见入口。输出绑定到实机任务的独立报告。
import { readFile } from "node:fs/promises";
import { resolve } from "node:path";
import { pathToFileURL } from "node:url";
import { createInterface } from "node:readline/promises";

const identifier = /^[a-zA-Z0-9_.-]{1,128}$/;
const atom =
    /^(?:[.#][a-zA-Z_][a-zA-Z0-9_-]*|\[(?:role|data-[a-zA-Z0-9_-]+)(?:="[a-zA-Z0-9_.-]+")?\])$/;

function check(condition, reason) {
    if (!condition) throw new Invalid(reason);
}
class Invalid extends Error {}

export function plan(input, now = Date.now()) {
    const { task, device, accountClass, entry, origin } = input;
    check(
        device?.environment === "TEST" &&
            device.enabled === true &&
            device.status === "ONLINE",
        "TEST_ONLY",
    );
    check(
        task?.deviceId === device.id &&
            task.host === device.host &&
            task.state === "PASSED",
        "TASK_MISMATCH",
    );
    check(
        task.checks?.some(
            (check) =>
                check.item === "DSM 菜单注册" && check.verdict === "PASS",
        ),
        "REGISTRATION_UNCONFIRMED",
    );
    check(
        [
            device.id,
            task.id,
            task.packageId,
            task.artifactId,
            entry?.appId,
        ].every((id) => typeof id === "string" && identifier.test(id)) &&
            typeof task.version === "string" &&
            /^[0-9][0-9.-]{0,254}$/.test(task.version) &&
            /^[a-f0-9]{64}$/.test(task.sha256),
        "INVALID_TARGET",
    );
    check(
        Number.isSafeInteger(task.completedAt) &&
            task.completedAt > 0 &&
            Number.isSafeInteger(device.lastSyncAt) &&
            device.lastSyncAt >= task.completedAt &&
            now >= device.lastSyncAt &&
            now - device.lastSyncAt <= 300000,
        "STALE_SNAPSHOT",
    );
    const installed = device.snapshot?.packages?.filter(
        (pkg) => pkg.packageId === task.packageId,
    );
    check(
        installed?.length === 1 &&
            installed[0].version === task.version &&
            installed[0].status === "RUNNING",
        "VERSION_MISMATCH",
    );
    check(
        ["ADMIN", "USER"].includes(accountClass) &&
            typeof entry.title === "string" &&
            entry.title.trim() === entry.title &&
            entry.title.length > 0 &&
            entry.title.length <= 128 &&
            !/[\r\n]/.test(entry.title),
        "INVALID_ACCOUNT_OR_TITLE",
    );
    check(
        [entry.menu, entry.item, entry.label].every(
            (s) => typeof s === "string" && s.length <= 128 && atom.test(s),
        ) && /^(?:id|data-[a-z0-9_-]{1,64})$/.test(entry.attribute),
        "INVALID_SELECTOR",
    );
    const url = new URL(origin);
    check(
        url.protocol === "https:" &&
            url.origin === origin &&
            url.hostname === device.host,
        "ORIGIN_MISMATCH",
    );
    return {
        origin,
        entry: {
            menu: entry.menu,
            item: entry.item,
            label: entry.label,
            attribute: entry.attribute,
            title: entry.title,
            appId: entry.appId,
        },
        evidence: {
            kind: "DSM_MENU_VISIBLE",
            environment: "TEST",
            taskId: task.id,
            deviceId: device.id,
            packageId: task.packageId,
            version: task.version,
            artifactId: task.artifactId,
            sha256: task.sha256,
            appId: entry.appId,
            accountClass,
            snapshotAt: device.lastSyncAt,
            registration: "PASS",
        },
    };
}

// 仅在当前可见菜单项中检查文字与标识，绝不返回 DOM、URL、用户名、表单值或其他套件清单。
function inspect({ origin, entry }) {
    if (location.origin !== origin) return "WRONG_ORIGIN";
    function visible(element) {
        if (
            !element ||
            !element.checkVisibility({
                opacityProperty: true,
                visibilityProperty: true,
            }) ||
            element.closest(
                '[hidden],[inert],[aria-hidden="true"],form,input,textarea,[contenteditable]',
            )
        )
            return false;
        const box = element.getBoundingClientRect();
        return (
            box.width > 0 &&
            box.height > 0 &&
            box.right > 0 &&
            box.bottom > 0 &&
            box.left < innerWidth &&
            box.top < innerHeight
        );
    }
    const menus = Array.from(document.querySelectorAll(entry.menu)).filter(
        visible,
    );
    if (menus.length !== 1) return "OPEN_ONE_MENU";
    const items = Array.from(menus[0].querySelectorAll(entry.item));
    if (!items.length) return "NO_MENU_ITEMS";
    const matches = items.filter(
        (item) => item.getAttribute(entry.attribute) === entry.appId,
    );
    if (!matches.length)
        return items.some((item) => item.hasAttribute(entry.attribute))
            ? "APP_NOT_FOUND"
            : "NO_APP_ID";
    if (matches.length > 1) return "MULTIPLE_MATCHES";
    const item = matches[0];
    if (!visible(item)) return "ENTRY_HIDDEN";
    const labels = Array.from(item.querySelectorAll(entry.label)).filter(
        visible,
    );
    if (labels.length !== 1) return "NO_VISIBLE_LABEL";
    const label = labels[0];
    const box = label.getBoundingClientRect();
    const top = document.elementFromPoint(
        box.left + box.width / 2,
        box.top + box.height / 2,
    );
    if (!top || !label.contains(top)) return "LABEL_OBSCURED";
    const normalize = (value) =>
        value.trim().replace(/\s+/gu, " ").normalize("NFC");
    return normalize(label.innerText) === normalize(entry.title)
        ? "MATCHED"
        : "WRONG_TITLE";
}

export async function verify(page, input) {
    const { entry, origin, evidence } = plan(input);
    const reason = await page.evaluate(inspect, { entry, origin });
    const verdict =
        reason === "MATCHED"
            ? "PASS"
            : ["ENTRY_HIDDEN", "APP_NOT_FOUND", "WRONG_TITLE"].includes(reason)
              ? "FAIL"
              : "REVIEW";
    return { ...evidence, checkedAt: Date.now(), verdict, reason };
}

export async function playwright() {
    const custom = process.env.SSPKS_MENU_PLAYWRIGHT_MODULE;
    return import(custom ? pathToFileURL(resolve(custom)).href : "playwright");
}

async function main() {
    check(
        process.argv.length === 4 &&
            process.argv[2] === "--isolated-test" &&
            process.stdin.isTTY,
        "INTERACTIVE_TEST_ONLY",
    );
    const file = await readFile(process.argv[3], "utf8");
    const input = JSON.parse(file);
    const { origin } = plan(input);
    const { chromium } = await playwright();
    const browser = await chromium.launch({
        headless: false,
        executablePath: process.env.SSPKS_MENU_BROWSER,
    });
    try {
        const context = await browser.newContext({
            acceptDownloads: false,
            serviceWorkers: "block",
        });
        const page = await context.newPage();
        await page.goto(origin, {
            waitUntil: "domcontentloaded",
            timeout: 30000,
        });
        const prompt = createInterface({
            input: process.stdin,
            output: process.stderr,
        });
        try {
            await prompt.question(
                "请仅在隔离测试 DSM 浏览器窗口登录。完成登录后回终端按回车，再切回浏览器，打开主菜单并切换到目标应用所在页。\n",
            );
        } finally {
            prompt.close();
        }
        if ((await page.evaluate(() => location.origin)) === origin) {
            process.stderr.write(
                "请在 60 秒内切回浏览器，菜单打开 5 秒后将检查当前页。\n",
            );
            await page
                .waitForFunction(
                    ({ origin, menu }) =>
                        location.origin !== origin ||
                        (document.hasFocus() &&
                            Array.from(document.querySelectorAll(menu)).some(
                                (node) =>
                                    node.checkVisibility({
                                        opacityProperty: true,
                                        visibilityProperty: true,
                                    }),
                            )),
                    { origin, menu: input.entry.menu },
                    { timeout: 60000 },
                )
                .catch(() => {});
            await new Promise((resolve) => setTimeout(resolve, 5000));
        }
        const result = await verify(page, input);
        console.log(JSON.stringify(result));
        process.exitCode =
            result.verdict === "PASS" ? 0 : result.verdict === "FAIL" ? 1 : 2;
    } finally {
        await browser.close();
    }
}

if (
    process.argv[1] &&
    pathToFileURL(resolve(process.argv[1])).href === import.meta.url
) {
    main().catch((error) => {
        console.log(
            JSON.stringify({
                verdict: "REVIEW",
                reason:
                    error instanceof Invalid
                        ? error.message
                        : "INPUT_OR_BROWSER_ERROR",
            }),
        );
        process.exitCode = 2;
    });
}
