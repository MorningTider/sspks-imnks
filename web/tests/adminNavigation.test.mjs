import assert from "node:assert/strict";
import { test } from "node:test";
import {
    workGroups,
    configurationGroups,
    menuGroups,
    filterMenu,
    environmentPanels,
    environmentPanel,
    panelSection,
} from "../src/utils/adminNavigation.ts";

function itemIds(groups) {
    return groups.flatMap((group) => group.items.map((item) => item.id));
}

test("所有原有入口仍可到达，配置与运行页面不重复", () => {
    const ids = itemIds(menuGroups);
    assert.equal(new Set(ids).size, ids.length);
    assert.equal(
        new Set(menuGroups.map((group) => group.title)).size,
        menuGroups.length,
    );
    const previous = `packages reviews releases upload sources signing publishing
        upstream discovery workflow auto-acceptance workflow-library project-space
        run-monitor workflow-logs approval-inbox schedules git-credentials
        build-environments resource-fetch routes workers build-history devices
        acceptance ai budgets ai-mcp mcp-access ai-skills account member-access
        platform-monitor events audit notifications storage monitoring retention
        network settings`;
    for (const id of previous.split(/\s+/)) assert.ok(ids.includes(id), id);
    assert.ok(itemIds(workGroups).includes("worker-status"));
    assert.ok(itemIds(configurationGroups).includes("workers"));
    assert.deepEqual(
        itemIds(
            configurationGroups.filter((group) => group.title === "网络与下载"),
        ),
        [
            "network",
            "dependencySources",
            "routes",
            "resource-fetch",
            "git-credentials",
        ],
    );
});

test("原构建环境十个面板均有独立侧栏入口，内部跳转能选中同一菜单", () => {
    const ids = itemIds(menuGroups);
    for (const panel of environmentPanels) {
        const section = panelSection(panel);
        assert.ok(ids.includes(section), section);
        assert.equal(environmentPanel(section), panel);
    }
    assert.equal(environmentPanel("build-environments"), "catalog");
    assert.equal(environmentPanel("network"), undefined);
    assert.equal(environmentPanel("constructor"), undefined);
});

test("菜单搜索支持职责、旧名称、多关键词和英文大小写，过滤不修改原菜单", () => {
    const search = (text) => itemIds(filterMenu(menuGroups, text));
    assert.deepEqual(search("下载 NUGET 代理"), ["dependencySources"]);
    assert.deepEqual(search("  docker  预热 "), ["images"]);
    assert.deepEqual(search("依赖镜像源"), ["routes"]);
    assert.deepEqual(search("不存在的功能"), []);
    assert.deepEqual(search("  "), itemIds(menuGroups));
    assert.deepEqual(
        search("运行监控"),
        itemIds(menuGroups.filter((group) => group.title === "运行监控")),
    );
});
