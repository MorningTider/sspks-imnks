<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from "vue";
import {
    type DependencyRepository,
    type DependencyTimeout,
    readDependencySources,
    type DependencyRoute,
    type DependencyTransfer,
    saveDependencySources,
    type DependencyDirectory,
    type DependencyGroup,
} from "../api/dependencySources";
import { formatDateTime } from "../utils/dateTime";
import { formatFileSize } from "../utils/packageFile";
import { confirmAdmin } from "../utils/adminConfirmation";
import {
    defaultEndpoint,
    defaultName,
    protocolBase,
} from "../utils/dependencyCatalog";

import DependencyVerificationHistory from "./DependencyVerificationHistory.vue";
import DependencyTimeoutDialog from "./DependencyTimeoutDialog.vue";
import DependencyCatalogDialog from "./DependencyCatalogDialog.vue";
import NetworkCatalogDialog from "./NetworkCatalogDialog.vue";
import { useDependencyChecks } from "../utils/useDependencyChecks";
import { requestErrorCode, revisionConflict } from "../api/request";

const emit = defineEmits<{ dirty: [value: boolean] }>();
const timeoutDialog = ref<InstanceType<typeof DependencyTimeoutDialog>>();
const timeoutDirty = ref(false);
const timeoutNotice = ref("");
const editor = ref<InstanceType<typeof DependencyCatalogDialog>>();
const network = ref<InstanceType<typeof NetworkCatalogDialog>>();
const conflicted = ref(false);
const current = ref<DependencyDirectory>();
const draft = ref<DependencyGroup[]>([]);
const active = ref("");
const selector = ref<HTMLSelectElement>();
const busy = ref(false);
const issue = ref("");
const notice = ref("");

const ecosystem = computed(() =>
    current.value?.ecosystems.find((item) => item.id === active.value),
);
const metadata = computed(() => active.value.startsWith("tool-"));
const choices = computed(
    () =>
        current.value?.repositories.filter(
            (item) => item.ecosystem === active.value,
        ) ?? [],
);
const routes = computed(() => routesFor(active.value));
const fallback = computed(
    () => current.value && defaultEndpoint(current.value, active.value),
);
const fallbackName = computed(
    () => current.value && defaultName(current.value, active.value),
);
const choiceIds = computed(() => [
    ...choices.value.map((item) => item.id),
    ...(fallback.value ? ["@official"] : []),
]);
const dirty = computed(
    () =>
        current.value &&
        JSON.stringify(current.value.groups) !== JSON.stringify(draft.value),
);
watch(
    () => !!dirty.value || timeoutDirty.value,
    (value) => emit("dirty", value),
);
watch(active, () => {
    timeoutNotice.value = "";
});
function savedTimeout(label: string, value: DependencyTimeout) {
    clearChecks();
    timeoutNotice.value =
        label +
        " 的检测时限已保存。连接 " +
        value.connectSeconds +
        " 秒，文件验证 " +
        value.fileSeconds +
        " 秒。";
}
function invalidGroup(group: DependencyGroup) {
    const data = current.value;
    if (!data) return "";
    const name =
        data.ecosystems.find((e) => e.id === group.ecosystem)?.label ??
        group.ecosystem;
    if (!group.routes.length && !defaultEndpoint(data, group.ecosystem))
        return name + " 没有可用默认源，请保留至少一个出口。";
    const seen = new Set<string>();
    for (const route of group.routes) {
        if (
            route.source === "@official"
                ? !defaultEndpoint(data, group.ecosystem)
                : !data.repositories.some(
                      (repo) =>
                          repo.ecosystem === group.ecosystem &&
                          repo.id === route.source,
                  )
        )
            return name + " 的源已撤销，请重新选择。";
        if (!["@inherit", "@direct", ...data.proxies].includes(route.proxy))
            return name + " 的代理已撤销，请重新选择。";
        const key = route.source + "/" + route.proxy;
        if (seen.has(key)) return name + " 有重复的来源与代理组合，请调整。";
        seen.add(key);
    }
    return "";
}
const validation = computed(() => {
    const groupIssue = draft.value.map(invalidGroup).find(Boolean);
    if (groupIssue) return groupIssue;
    for (const item of current.value?.ecosystems ?? []) {
        if (!routesFor(item.id).length) {
            const problem = invalidGroup({ ecosystem: item.id, routes: [] });
            if (problem) return problem;
        }
    }
    return "";
});
const selectedIssue = computed(() =>
    invalidGroup({ ecosystem: active.value, routes: routes.value }),
);

const { checks, checking, verifying, clearChecks, runChecks } =
    useDependencyChecks();
watch([active, draft], clearChecks, { deep: true, flush: "sync" });

function usesNugetRoutes(data: DependencyDirectory, id: string) {
    if (id !== "nuget-files" || routesFor(id).length) return false;
    const files = data.ecosystems.find((item) => item.id === id);
    const metadata = data.ecosystems.find((item) => item.id === "nuget");
    if (
        !files ||
        !metadata ||
        defaultEndpoint(data, id)?.base !== protocolBase(files)
    )
        return false;
    const parent = defaultEndpoint(data, metadata.id);
    return (
        !!routesFor(metadata.id).length ||
        (!!parent && parent.base !== protocolBase(metadata))
    );
}
const inheritNuget = computed(
    () => !!current.value && usesNugetRoutes(current.value, active.value),
);
const inheritedRoutes = computed(() => {
    if (!inheritNuget.value || !current.value) return [];
    const saved = routesFor("nuget");
    return saved.length ? saved : [{ source: "@official", proxy: "@inherit" }];
});
const inheritedDefault = computed(() =>
    current.value &&
    inheritedRoutes.value.some((row) => row.source === "@official")
        ? defaultEndpoint(current.value, "nuget")
        : undefined,
);
async function checkRoutes(file = false) {
    if (
        busy.value ||
        checking.value ||
        !current.value ||
        !ecosystem.value ||
        selectedIssue.value ||
        inheritNuget.value ||
        conflicted.value
    )
        return;
    const selected = routes.value.length
        ? routes.value
        : [{ source: "@official", proxy: "@inherit" }];
    await runChecks(current.value.catalog, active.value, selected, file);
}

const conflictMessage =
    "依赖源已在其他页面更新。请先复制草稿，再重新加载最新修订。";
function refreshDirectory(next: DependencyDirectory) {
    clearChecks();
    // 不能让另一个编辑者变更同名源的目标后，旧草稿在无提示的情况下切到新地址。
    const old = current.value;
    const changedReference =
        dirty.value &&
        draft.value.some((group) =>
            group.routes.some((route) => {
                if (route.source === "@official")
                    return (
                        !old ||
                        defaultEndpoint(old, group.ecosystem)?.base !==
                            defaultEndpoint(next, group.ecosystem)?.base
                    );
                const previous = old?.repositories.find(
                    (row) => row.id === route.source,
                );
                const updated = next.repositories.find(
                    (row) => row.id === route.source,
                );
                return (
                    previous?.base !== updated?.base ||
                    previous?.kind !== updated?.kind ||
                    previous?.credential !== updated?.credential ||
                    previous?.ecosystem !== updated?.ecosystem
                );
            }),
        );
    const changedDefault = old?.groups.some(
        (group) =>
            !routesFor(group.ecosystem).length &&
            defaultEndpoint(old, group.ecosystem)?.base !==
                defaultEndpoint(next, group.ecosystem)?.base,
    );
    if (
        dirty.value &&
        (old?.revision !== next.revision || changedReference || changedDefault)
    ) {
        conflicted.value = true;
        issue.value = conflictMessage;
        return;
    }
    if (!dirty.value) draft.value = JSON.parse(JSON.stringify(next.groups));
    current.value = next;
}
async function refreshOptions(item?: DependencyRepository, order?: string) {
    if (busy.value) return;
    busy.value = true;
    clearChecks();
    issue.value = notice.value = "";
    try {
        const next = await readDependencySources();
        if (!next) throw new Error("未取得最新的依赖源目录。");
        refreshDirectory(next);
        if (conflicted.value) return;
        if (order) {
            active.value = order;
            await nextTick();
            selector.value?.scrollIntoView({ block: "center" });
            notice.value = "使用上移、下移排列出口，点「保存全部生态」后生效。";
        } else if (item) {
            active.value = item.ecosystem;
            const source =
                item.id === "@official"
                    ? fallback.value
                    : choices.value.find((row) => row.id === item.id);
            if (
                !source ||
                source.base !== item.base ||
                source.kind !== item.kind ||
                source.credential !== item.credential ||
                routes.value.length >= 8 ||
                routes.value.some((row) => row.source === item.id)
            ) {
                issue.value = "出口列表或可用源已更改，请核对后手动添加。";
                return;
            }
            add(item.id);
        } else {
            notice.value = "已更新可用来源与代理。";
        }
    } catch (error) {
        issue.value =
            error instanceof Error
                ? error.message
                : "无法更新依赖源，请重新加载。";
        conflicted.value = true;
    } finally {
        busy.value = false;
    }
}
function routeLabel(route: DependencyRoute) {
    const source =
        route.source === "@official" ? fallbackName.value : route.source;
    const proxy =
        route.proxy === "@inherit"
            ? metadata.value
                ? "继承工具目录代理"
                : "继承依赖代理"
            : route.proxy === "@direct"
              ? "直连"
              : route.proxy;
    return source + " · " + proxy;
}

const sharedOrigin = computed(() =>
    current.value?.ecosystems.some(
        (entry) =>
            entry.id !== active.value &&
            !entry.id.startsWith("tool-") &&
            entry.origin === ecosystem.value?.origin,
    ),
);
const activityWorker = ref("");
const observedWorkers = computed(() =>
    [
        ...new Set(
            (current.value?.activity ?? []).flatMap((item) =>
                item.workerName ? [item.workerName] : [],
            ),
        ),
    ].sort(),
);
watch(observedWorkers, (names) => {
    if (activityWorker.value && !names.includes(activityWorker.value))
        activityWorker.value = "";
});
const recent = computed(() => {
    // Worker 上报实际采用的代理，继承策略可能已解析成直连或一个具体别名。
    const seen = new Set<string>();
    const rows: {
        reportedAt: number;
        workerName?: string | null;
        transfer: DependencyTransfer;
    }[] = [];
    for (const report of current.value?.activity ?? []) {
        if (activityWorker.value && report.workerName !== activityWorker.value)
            continue;
        for (const transfer of report.transfers ?? []) {
            if (transfer.origin !== ecosystem.value?.origin) continue;
            if (transfer.ecosystem && transfer.ecosystem !== active.value)
                continue;
            if (
                sharedOrigin.value &&
                !transfer.ecosystem &&
                transfer.source !== "@official" &&
                !choices.value.some((row) => row.id === transfer.source)
            )
                continue;
            const key = transfer.source + "/" + transfer.proxy;
            if (seen.has(key)) continue;
            seen.add(key);
            rows.push({
                reportedAt: report.reportedAt,
                workerName: report.workerName,
                transfer,
            });
        }
    }
    return rows;
});

function successRate(row: DependencyTransfer) {
    if (!(row.requests > 0) || row.successes == null) return "—";
    const percent = ((100 * row.successes) / row.requests).toLocaleString(
        "zh-CN",
        { maximumFractionDigits: 1 },
    );
    return percent + "%（" + row.successes + "/" + row.requests + "）";
}
function throughput(row: DependencyTransfer) {
    return row.elapsedMillis > 0 && row.bytes != null
        ? formatFileSize((1000 * row.bytes) / row.elapsedMillis) + "/s"
        : "—";
}

function routesFor(id: string) {
    return draft.value.find((group) => group.ecosystem === id)?.routes ?? [];
}

function add(sourceId?: string) {
    if (!active.value || routes.value.length >= 8) return;
    const source =
        sourceId ??
        choiceIds.value.find(
            (id) => !routes.value.some((item) => item.source === id),
        ) ??
        fallback.value?.id ??
        choiceIds.value[0];
    if (!source || !choiceIds.value.includes(source)) return;
    const route = { source, proxy: "@inherit" };
    if (routes.value.length) routes.value.push(route);
    else draft.value.push({ ecosystem: active.value, routes: [route] });
    notice.value = "";
}

function move(index: number, by: number) {
    const target = index + by;
    if (target < 0 || target >= routes.value.length) return;
    const [item] = routes.value.splice(index, 1);
    routes.value.splice(target, 0, item);
}

function remove(index: number) {
    routes.value.splice(index, 1);
    if (!routes.value.length)
        draft.value = draft.value.filter(
            (group) => group.ecosystem !== active.value,
        );
}

function resetDescription(data: DependencyDirectory, id: string) {
    const group = data.ecosystems.find((item) => item.id === id);
    const base = defaultEndpoint(data, id)?.base;
    if (usesNugetRoutes(data, id))
        return (group?.label ?? id) + " 将跟随 NuGet V3 的出口顺序";
    return (group?.label ?? id) + " 将恢复默认出口 " + base;
}

async function sync(save = false) {
    if (
        busy.value ||
        (save && (!current.value || validation.value || conflicted.value))
    )
        return;
    const data = current.value;
    if (save && data?.defaults) {
        const resetGroups = data.groups.filter(
            (group) => !routesFor(group.ecosystem).length,
        );
        if (
            resetGroups.length &&
            !(await confirmAdmin({
                title: "恢复默认出口？",
                message: resetGroups
                    .map((group) => resetDescription(data, group.ecosystem))
                    .join("。"),
                confirmLabel: "恢复并保存",
            }))
        )
            return;
    }
    if (
        !save &&
        dirty.value &&
        !(await confirmAdmin({
            title: "放弃未保存的依赖源修改？",
            message: "将重新加载所有生态的已保存顺序。",
            confirmLabel: "重新加载",
        }))
    )
        return;
    clearChecks();
    busy.value = true;
    issue.value = notice.value = "";
    try {
        const data =
            save && current.value
                ? await saveDependencySources(current.value, draft.value)
                : await readDependencySources();
        if (!data) throw new Error("未取得依赖源目录。");
        conflicted.value = false;
        current.value = data;
        draft.value = JSON.parse(JSON.stringify(data.groups));
        if (!data.ecosystems.some((item) => item.id === active.value))
            active.value = data.ecosystems[0]?.id ?? "";
        if (save)
            notice.value =
                "已保存修订 " +
                data.revision +
                "。新的平台查询和 Worker 任务将使用此顺序。";
    } catch (error) {
        const code = requestErrorCode(error);
        conflicted.value =
            conflicted.value ||
            code === "0090192" ||
            (!code && revisionConflict(error));
        issue.value = conflicted.value
            ? conflictMessage
            : error instanceof Error
              ? error.message
              : "读取或保存依赖源失败。";
    } finally {
        busy.value = false;
    }
}
onMounted(() => sync());
</script>
<template>
    <section class="card dependency-sources">
        <header>
            <h2>自动构建依赖源 · 修订 {{ current?.revision ?? "—" }}</h2>
            <div class="actions">
                <button
                    v-if="current"
                    type="button"
                    :disabled="busy || checking || conflicted"
                    @click="editor?.open(active)"
                >
                    管理依赖源
                </button>
                <button
                    v-if="current"
                    class="secondary"
                    type="button"
                    :disabled="busy || checking || conflicted"
                    @click="network?.openProxy()"
                >
                    管理代理
                </button>
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="sync()"
                >
                    重新加载
                </button>
            </div>
        </header>
        <p v-if="issue" role="alert" class="error">{{ issue }}</p>
        <p v-if="notice && !dirty" role="status">{{ notice }}</p>
        <fieldset v-if="current" :disabled="busy">
            <p v-if="current.requiresReview" role="alert" class="error">
                部署授权已变化。请先在「管理依赖源」核对并保存当前目录，再核对各项出口并「保存全部生态」。
            </p>
            <p v-if="metadata">
                平台按顺序查询工具版本和校验摘要。未配置顺序时使用默认源和工具目录代理。仅对超时、临时网络错误、限流和服务暂时不可用尝试下一出口。修改后需重新核验对应的工具目录缓存。这里的选择不会下发给
                Worker。
            </p>
            <p v-else>
                Worker
                按顺序下载锁定的依赖。未配置顺序时使用默认源和平台依赖代理。设置顺序后仅访问列表中的出口。
            </p>
            <label
                >平台查询与 Worker 下载
                <select v-model="active" ref="selector">
                    <option
                        v-for="item in current.ecosystems"
                        :key="item.id"
                        :value="item.id"
                    >
                        {{ item.label }} ·
                        {{
                            routesFor(item.id).length
                                ? routesFor(item.id).length + " 个出口"
                                : "默认"
                        }}
                    </option>
                </select>
            </label>
            <div v-if="fallback && !inheritNuget" class="actions">
                <p>
                    {{ fallbackName }} <code>{{ fallback.base }}</code>
                </p>
                <button
                    v-if="current.defaults && !routes.length && !inheritNuget"
                    type="button"
                    class="secondary"
                    :disabled="checking || conflicted || dirty"
                    @click="editor?.open(active, fallback.id)"
                >
                    编辑地址
                </button>
            </div>
            <p v-else-if="!fallback" class="muted">
                默认源已停用或删除，仅使用指定出口。
            </p>
            <p v-if="active === 'nuget'" class="muted">
                NuGet
                元数据需要注册记录和目录摘要。要单独走代理，请先在「管理代理」登记代理，再为对应出口选择该代理并验证文件。包文件可在「NuGet
                包文件」中单独设置。
            </p>
            <p v-if="inheritNuget">
                当前文件下载沿用 NuGet V3 的顺序。
                <template v-if="inheritedDefault">
                    V3 默认源为 <code>{{ inheritedDefault.base }}</code>。
                </template>
                添加独立出口后可单独验证文件源。
            </p>
            <p v-else-if="!routes.length && fallback">
                沿用默认设置。添加出口后，可把{{ fallbackName }}列为备用。
            </p>
            <p v-else-if="routes.length > 1 && !selectedIssue" class="muted">
                临时故障时按顺序自动切换 ·
                {{ routes.map(routeLabel).join(" → ") }}
            </p>
            <div v-for="(route, index) in routes" :key="index" class="route">
                <label
                    >{{ index === 0 ? "首选源" : "备用源 " + index }}
                    <select v-model="route.source">
                        <option v-if="fallback" value="@official">
                            {{ fallbackName }} · {{ fallback.base }}
                        </option>
                        <option
                            v-for="item in choices"
                            :key="item.id"
                            :value="item.id"
                        >
                            {{
                                item.kind === "PRIVATE"
                                    ? "私有仓库"
                                    : "国内镜像"
                            }}
                            · {{ item.id }} · {{ item.base
                            }}{{ item.credential ? " · Worker 认证" : "" }}
                        </option>
                    </select>
                </label>
                <label
                    >代理
                    <select v-model="route.proxy">
                        <option value="@inherit">
                            {{ metadata ? "继承工具目录代理" : "继承依赖代理" }}
                        </option>
                        <option value="@direct">直连</option>
                        <option
                            v-for="alias in current.proxies"
                            :key="alias"
                            :value="alias"
                        >
                            {{ alias }}
                        </option>
                    </select>
                </label>
                <div class="actions">
                    <button
                        type="button"
                        class="secondary"
                        v-if="current.defaults"
                        :disabled="checking || conflicted || dirty"
                        @click="editor?.open(active, route.source)"
                    >
                        编辑地址
                    </button>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="index === 0"
                        @click="move(index, -1)"
                    >
                        上移
                    </button>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="index + 1 === routes.length"
                        @click="move(index, 1)"
                    >
                        下移
                    </button>
                    <button
                        type="button"
                        class="secondary"
                        @click="remove(index)"
                    >
                        移除
                    </button>
                </div>
            </div>
            <div class="actions">
                <button
                    type="button"
                    class="secondary"
                    :disabled="routes.length >= 8 || !choiceIds.length"
                    @click="add()"
                >
                    添加出口
                </button>
                <button
                    type="button"
                    class="secondary"
                    :disabled="
                        !ecosystem ||
                        checking ||
                        !!selectedIssue ||
                        conflicted ||
                        inheritNuget
                    "
                    @click="checkRoutes()"
                >
                    {{ checking && !verifying ? "检测中…" : "检测出口" }}
                </button>
                <button
                    type="button"
                    class="secondary"
                    :disabled="
                        !ecosystem ||
                        checking ||
                        !!selectedIssue ||
                        conflicted ||
                        inheritNuget
                    "
                    @click="checkRoutes(true)"
                >
                    {{ checking && verifying ? "验证中…" : "验证文件" }}
                </button>
                <button
                    type="button"
                    class="secondary"
                    v-if="ecosystem"
                    :disabled="checking"
                    @click="timeoutDialog?.open(ecosystem)"
                >
                    检测超时
                </button>
                <button
                    type="button"
                    :disabled="
                        (!dirty && !current.requiresReview) ||
                        !!validation ||
                        conflicted
                    "
                    @click="sync(true)"
                >
                    保存全部生态
                </button>
            </div>
            <p v-if="timeoutNotice" role="status">{{ timeoutNotice }}</p>
            <p v-if="validation" role="alert" class="error">{{ validation }}</p>
            <p v-if="dirty">
                有未保存的修改。请先保存顺序再编辑在用地址。移除全部出口将恢复该生态默认设置，未启用默认源时至少保留一个出口。
            </p>
            <p>
                「检测出口」检查连通性，「验证文件」下载固定样本并核验内容。两项均由平台按当前草稿逐条执行，不保存设置，也不使用
                Worker 的私有仓库凭据。
            </p>
            <section v-if="checks.length" aria-live="polite" class="report">
                <h3>
                    {{ verifying ? "文件验证" : "平台检测" }} ·
                    {{ ecosystem?.label }}
                </h3>
                <p
                    v-for="row in checks"
                    :key="row.source + '/' + row.proxy"
                    :class="{ error: row.failed }"
                >
                    <strong>{{ routeLabel(row) }}</strong> · {{ row.message
                    }}<br v-if="row.sha256" /><code v-if="row.sha256"
                        >SHA-256 {{ row.sha256 }}</code
                    >
                </p>
            </section>
            <DependencyVerificationHistory
                v-if="ecosystem && current"
                :directory="current"
                :ecosystem="active"
                :routes="inheritNuget ? inheritedRoutes : routes"
                :inherited-default="inheritedDefault?.base"
                :disabled="
                    checking ||
                    !!selectedIssue ||
                    conflicted ||
                    (inheritNuget && !!validation)
                "
                :refresh="checking || timeoutNotice"
            />
            <section v-if="ecosystem && !metadata" class="report">
                <h3>Worker 实际下载 · {{ ecosystem.label }}</h3>
                <label v-if="observedWorkers.length">
                    筛选执行实例
                    <select v-model="activityWorker">
                        <option value="">全部实例</option>
                        <option
                            v-for="name in observedWorkers"
                            :key="name"
                            :value="name"
                        >
                            {{ name }}
                        </option>
                    </select>
                </label>
                <p
                    v-if="
                        sharedOrigin &&
                        recent.some((row) => !row.transfer.ecosystem)
                    "
                    class="muted"
                >
                    旧版 Worker
                    按域名汇总，默认源统计可能包含其他类型的请求。新版按元数据和包文件分别统计。
                </p>
                <p v-if="!recent.length">
                    暂无该生态的 Worker 下载记录。旧版 Worker 可能没有上报统计。
                </p>
                <template v-else>
                    <p>
                        按实际来源和代理展示最近 50
                        次构建中各出口最后一次上报的数据。继承的代理可能显示为直连或具体代理。冷却状态以上报时为准。
                    </p>
                    <div class="history">
                        <table>
                            <thead>
                                <tr>
                                    <th>来源与代理</th>
                                    <th>执行实例</th>
                                    <th>上报时间（北京）</th>
                                    <th>成功率（成功/请求）</th>
                                    <th>临时失败</th>
                                    <th>平均吞吐量</th>
                                    <th>当时状态</th>
                                </tr>
                            </thead>
                            <tbody>
                                <tr
                                    v-for="{
                                        transfer,
                                        reportedAt,
                                        workerName,
                                    } in recent"
                                    :key="
                                        transfer.source + '/' + transfer.proxy
                                    "
                                >
                                    <th scope="row">
                                        {{ routeLabel(transfer) }}
                                    </th>
                                    <td>{{ workerName || "未记录" }}</td>
                                    <td>{{ formatDateTime(reportedAt) }}</td>
                                    <td>{{ successRate(transfer) }}</td>
                                    <td>{{ transfer.transient ?? "—" }}</td>
                                    <td>{{ throughput(transfer) }}</td>
                                    <td>
                                        {{
                                            transfer.cooling == null
                                                ? "—"
                                                : transfer.cooling
                                                  ? "冷却中"
                                                  : "未冷却"
                                        }}
                                    </td>
                                </tr>
                            </tbody>
                        </table>
                    </div>
                </template>
            </section>
            <p v-if="!metadata">
                超时、缺失文件、限流或服务暂不可用时，依次尝试备用源。认证、证书、跳转或完整性检查失败会停止下载。涉及私有包时，请只选择可信的内网出口，避免向公共站点发送包名。
            </p>
            <details>
                <summary>如何增加私有仓库和代理</summary>
                <p>
                    在「管理依赖源」选择语言与依赖类型，可新增、编辑、启停或删除预置源和自定义源。启用后可添加到出口草稿。在「管理代理」登记代理，返回为各出口选择代理并点击「保存全部生态」。
                </p>
                <p>
                    需要认证的仓库请在 Worker 的
                    <code>SPK_DEPENDENCY_AUTH_DIRECTORY</code>
                    目录登记认证文件。平台查询只允许无需认证的接口。每组最多 8
                    个出口，Maven 主源和独立校验源须使用不同主机。
                </p>
            </details>
        </fieldset>
        <DependencyTimeoutDialog
            ref="timeoutDialog"
            @dirty="timeoutDirty = $event"
            @saved="savedTimeout"
        />
        <DependencyCatalogDialog
            v-if="current"
            ref="editor"
            :directory="current"
            :draft="draft"
            @refresh="refreshOptions"
        />
        <NetworkCatalogDialog ref="network" @saved="refreshOptions()" />
    </section>
</template>
<style scoped>
.dependency-sources header,
.actions {
    display: flex;
    align-items: center;
    gap: 0.6rem;
    flex-wrap: wrap;
}
.dependency-sources header {
    justify-content: space-between;
}
.dependency-sources fieldset {
    display: grid;
    gap: 1rem;
    border: 0;
    padding: 0;
    min-width: 0;
}
.dependency-sources p {
    margin: 0;
    overflow-wrap: anywhere;
}
.dependency-sources label {
    display: grid;
    gap: 0.4rem;
    min-width: 0;
}
.dependency-sources select {
    width: 100%;
    min-width: 0;
    text-overflow: ellipsis;
}
.route {
    display: grid;
    grid-template-columns: minmax(0, 2fr) minmax(10rem, 1fr) minmax(
            10rem,
            auto
        );
    align-items: end;
    gap: 0.75rem;
}
.report {
    min-width: 0;
    display: grid;
    gap: 0.6rem;
}
.report h3 {
    margin: 0;
}
.history {
    min-width: 0;
    overflow: auto;
    max-height: 22rem;
}
.history table {
    width: 100%;
    white-space: nowrap;
}
.dependency-sources details p {
    margin-top: 0.7rem;
}
@media (max-width: 900px) {
    .route {
        grid-template-columns: minmax(0, 1fr);
    }
}
</style>
