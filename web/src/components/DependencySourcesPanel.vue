<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import {
    readDependencySources,
    saveDependencySources,
    type DependencyDirectory,
    type DependencyGroup,
} from "../api/dependencySources";
import { confirmAdmin } from "../utils/adminConfirmation";

const current = ref<DependencyDirectory>();
const draft = ref<DependencyGroup[]>([]);
const active = ref("");
const busy = ref(false);
const issue = ref("");
const notice = ref("");

const ecosystem = computed(() =>
    current.value?.ecosystems.find((item) => item.id === active.value),
);
const choices = computed(
    () =>
        current.value?.repositories.filter(
            (item) => item.ecosystem === active.value,
        ) ?? [],
);
const routes = computed(() => routesFor(active.value));
const dirty = computed(
    () =>
        current.value &&
        JSON.stringify(current.value.groups) !== JSON.stringify(draft.value),
);
const validation = computed(() => {
    const data = current.value;
    if (!data) return "";
    for (const group of draft.value) {
        const name =
            data.ecosystems.find((e) => e.id === group.ecosystem)?.label ??
            group.ecosystem;
        const seen = new Set<string>();
        for (const route of group.routes) {
            if (
                route.source !== "@official" &&
                !data.repositories.some(
                    (repo) =>
                        repo.ecosystem === group.ecosystem &&
                        repo.id === route.source,
                )
            )
                return name + " 的源已撤销，请重新选择。";
            if (!["@inherit", "@direct", ...data.proxies].includes(route.proxy))
                return name + " 的代理已撤销，请重新选择。";
            const key = route.source + "/" + route.proxy;
            if (seen.has(key))
                return name + " 有重复的来源与代理组合，请调整。";
            seen.add(key);
        }
    }
    return "";
});

function routesFor(id: string) {
    return draft.value.find((group) => group.ecosystem === id)?.routes ?? [];
}

function add() {
    if (!active.value || routes.value.length >= 8) return;
    const source =
        [...choices.value.map((item) => item.id), "@official"].find(
            (id) => !routes.value.some((item) => item.source === id),
        ) ?? "@official";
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

async function sync(save = false) {
    if (busy.value || (save && (!current.value || validation.value))) return;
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
    busy.value = true;
    issue.value = notice.value = "";
    try {
        const data =
            save && current.value
                ? await saveDependencySources(current.value, draft.value)
                : await readDependencySources();
        if (!data) throw new Error("未取得依赖源目录。");
        current.value = data;
        draft.value = JSON.parse(JSON.stringify(data.groups));
        if (!data.ecosystems.some((item) => item.id === active.value))
            active.value = data.ecosystems[0]?.id ?? "";
        if (save)
            notice.value =
                "已保存修订 " +
                data.revision +
                "。下次领取自动构建任务时生效。";
    } catch (error) {
        issue.value =
            error instanceof Error ? error.message : "读取或保存依赖源失败。";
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
            <button
                type="button"
                class="secondary"
                :disabled="busy"
                @click="sync()"
            >
                重新加载
            </button>
        </header>
        <p v-if="issue" role="alert" class="error">{{ issue }}</p>
        <p v-if="notice && !dirty" role="status">{{ notice }}</p>
        <fieldset v-if="current" :disabled="busy">
            <p v-if="current.requiresReview" role="alert" class="error">
                部署授权已变化。请核对所有来源后重新保存，恢复任务领取。
            </p>
            <p>
                Worker
                按顺序下载锁定的依赖。未设置的生态使用官方源和平台依赖代理。设置顺序后仅访问列表中的出口。
            </p>
            <label
                >语言生态与下载内容
                <select v-model="active">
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
            <p v-if="ecosystem">
                官方源
                <code
                    >https://{{ ecosystem.origin }}{{ ecosystem.prefix }}</code
                >
            </p>
            <p v-if="!routes.length">
                沿用默认设置。添加出口后，可把官方源列为备用。
            </p>
            <div v-for="(route, index) in routes" :key="index" class="route">
                <label
                    >{{ index === 0 ? "首选源" : "备用源 " + index }}
                    <select v-model="route.source">
                        <option value="@official">
                            官方源 · {{ ecosystem?.origin }}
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
                        <option value="@inherit">继承依赖代理</option>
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
                    :disabled="routes.length >= 8"
                    @click="add"
                >
                    添加出口
                </button>
                <button
                    type="button"
                    :disabled="
                        (!dirty && !current.requiresReview) || !!validation
                    "
                    @click="sync(true)"
                >
                    保存全部生态
                </button>
            </div>
            <p v-if="validation" role="alert" class="error">{{ validation }}</p>
            <p v-if="dirty">
                有未保存的修改。移除某一生态的全部出口将恢复该生态默认设置。
            </p>
            <p>
                超时、缺失文件、限流或服务暂不可用时，依次尝试备用源。认证、证书、跳转或完整性检查失败会停止下载。涉及私有包时，请只选择可信的内网出口，避免向公共站点发送包名。
            </p>
            <details>
                <summary>如何增加私有仓库和代理</summary>
                <p>
                    平台与 Worker 在部署时通过
                    <code>SPK_DEPENDENCY_REPOSITORIES</code> 登记允许访问的
                    HTTPS 仓库，通过
                    <code>SPK_APPROVED_PROXIES</code> 登记代理。认证文件只放在
                    Worker 的
                    <code>SPK_DEPENDENCY_AUTH_DIRECTORY</code>
                    目录内。凭据和代理地址不会下发给项目。
                </p>
                <p>
                    每组最多 8 个出口。Java 的 Maven
                    主源和独立校验源应由不同主机提供。此处仅影响 Worker
                    自动下载，不修改容器镜像、工具目录或项目脚本。
                </p>
            </details>
        </fieldset>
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
    grid-template-columns: minmax(0, 2fr) minmax(10rem, 1fr) auto;
    align-items: end;
    gap: 0.75rem;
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
