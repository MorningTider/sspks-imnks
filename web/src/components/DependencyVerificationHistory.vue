<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from "vue";
import {
    type DependencyDirectory,
    type DependencyRoute,
    type RecentVerification,
    queueDependencyProbe,
    readDependencyVerifications,
} from "../api/dependencySources";
import { defaultEndpoint, defaultName } from "../utils/dependencyCatalog";
import { formatDateTime } from "../utils/dateTime";
import { formatFileSize } from "../utils/packageFile";

const props = defineProps<{
    directory: DependencyDirectory;
    ecosystem: string;
    routes: DependencyRoute[];
    disabled: boolean;
    inheritedDefault?: string;
    refresh: boolean | string;
}>();

const workers = ref<string[]>([]);
const jobs = ref<RecentVerification[]>([]);
const worker = ref("");
const choice = ref(0);
const busy = ref(false);
const error = ref("");
const readError = ref("");
const routes = computed(() =>
    props.routes.length
        ? props.routes
        : defaultEndpoint(props.directory, props.ecosystem)
          ? [{ source: "@official", proxy: "@inherit" }]
          : [],
);
// 文件组和 V3 默认源共享 @official，单独探测时不能把 V3 改址误当成文件组默认地址。
const inheritedSelection = computed(
    () =>
        !!props.inheritedDefault &&
        routes.value[choice.value]?.source === "@official",
);
const sending = computed(() =>
    jobs.value.some((job) => job.worker === worker.value && !job.report),
);
const pending = computed(() => jobs.value.filter((job) => !job.report).length);
const summaries = computed(() =>
    jobs.value.filter(
        (job) => job.ecosystem === props.ecosystem || !job.report,
    ),
);
let loading: AbortController | undefined;
let timer: ReturnType<typeof setTimeout> | undefined;
let closed = false;

function describe(proxy: string | null) {
    if (proxy === "@inherit") return "继承出口";
    if (proxy === "@direct") return "直连";
    return proxy || "部署默认";
}
function label(id: string) {
    return (
        props.directory.ecosystems.find((item) => item.id === id)?.label ?? id
    );
}
async function refresh() {
    if (closed) return;
    clearTimeout(timer);
    loading?.abort();
    const controller = new AbortController();
    loading = controller;
    try {
        const data = await readDependencyVerifications(controller.signal);
        if (controller.signal.aborted) return;
        if (!data) throw new Error("未取得历史验证记录。");
        readError.value = "";
        workers.value = data.workers;
        jobs.value = data.jobs;
        if (!workers.value.includes(worker.value)) worker.value = "";
    } catch (err) {
        if (controller.signal.aborted) return;
        workers.value = [];
        jobs.value = [];
        readError.value =
            err instanceof Error ? err.message : "读取验证记录失败。";
    } finally {
        if (!controller.signal.aborted) {
            loading = undefined;
            if (pending.value) timer = setTimeout(refresh, 3000);
        }
    }
}

async function submit() {
    const route = routes.value[choice.value];
    if (
        props.disabled ||
        inheritedSelection.value ||
        !route ||
        !worker.value ||
        sending.value ||
        busy.value
    )
        return;
    error.value = "";
    busy.value = true;
    try {
        const job = await queueDependencyProbe(
            worker.value,
            props.directory.catalog,
            props.ecosystem,
            route,
        );
        if (!job?.id) throw new Error("未取得 Worker 探测标识。");
        await refresh();
    } catch (err) {
        error.value = err instanceof Error ? err.message : "无法提交探测。";
    } finally {
        busy.value = false;
    }
}
onMounted(refresh);
watch(() => [props.directory, props.ecosystem, props.refresh], refresh);
watch(
    () => [props.ecosystem, props.routes],
    () => {
        error.value = "";
        choice.value = 0;
    },
    { deep: true },
);
onUnmounted(() => {
    closed = true;
    loading?.abort();
    clearTimeout(timer);
});
</script>

<template>
    <section class="probe">
        <header>
            <h3>
                最近文件验证
                <span v-if="pending"> · {{ pending }} 项进行中</span>
            </h3>
            <button type="button" class="secondary" @click="refresh">
                刷新验证记录
            </button>
        </header>
        <p class="muted">
            离开页面后检测仍会继续。仅展示当前账号、当前配置下最近 10
            分钟的记录。切换生态可查看对应结果。
        </p>
        <p v-if="readError" role="alert" class="error">{{ readError }}</p>
        <details v-if="!ecosystem.startsWith('tool-')">
            <summary>指定 Worker 验证文件</summary>
            <p>
                只探测所选出口，不切换备用源，不保存草稿。私仓凭据由执行端读取。正式构建优先，领取等待上限
                90 秒。
            </p>
            <div v-if="workers.length" class="controls">
                <label
                    >执行实例<select v-model="worker">
                        <option value="">请选择空闲 Worker</option>
                        <option
                            v-for="name in workers"
                            :key="name"
                            :value="name"
                        >
                            {{ name }}
                        </option>
                    </select></label
                >
                <label
                    >探测出口<select v-model="choice">
                        <option
                            v-for="(route, index) in routes"
                            :key="index"
                            :value="index"
                        >
                            {{
                                route.source === "@official"
                                    ? inheritedDefault
                                        ? "V3 默认源 · " + inheritedDefault
                                        : defaultName(directory, ecosystem)
                                    : route.source
                            }}
                            · {{ describe(route.proxy) }}
                        </option>
                    </select></label
                >
                <button
                    type="button"
                    class="secondary"
                    :disabled="
                        disabled ||
                        busy ||
                        !worker ||
                        sending ||
                        !routes.length ||
                        inheritedSelection
                    "
                    @click="submit"
                >
                    {{ busy ? "提交中…" : sending ? "探测中…" : "提交探测" }}
                </button>
            </div>
            <p v-else class="muted">
                最近 90 秒未发现支持探测的空闲 HTTP
                Worker。请确认实例已更新、在线且空闲，再刷新记录。
            </p>
            <p v-if="inheritedSelection" class="muted">
                当前沿用 V3 默认源。请到 NuGet V3
                组探测该地址，或先为文件组设置独立出口。
            </p>
            <p v-if="error" role="alert" class="error">{{ error }}</p>
        </details>
        <p v-if="!summaries.length && !readError" class="muted">
            当前生态暂无验证记录。
        </p>
        <article
            v-for="job in summaries"
            :key="job.id"
            :class="{ error: job.report && !job.report.ok }"
        >
            <strong
                >{{ job.worker || "平台" }} · {{ label(job.ecosystem) }} ·
                {{
                    job.source === "@official"
                        ? defaultName(directory, job.ecosystem)
                        : job.source
                }}</strong
            >
            · {{ describe(job.proxy)
            }}<template v-if="job.proxy === '@inherit'"
                >（{{
                    job.resolvedProxy === "@inherit"
                        ? "部署代理"
                        : describe(job.resolvedProxy)
                }}）</template
            >
            · {{ formatDateTime(job.startedAt) }}
            <div v-if="job.report">
                {{ job.report.result }}
                <span v-if="job.report.bytes">
                    · {{ formatFileSize(job.report.bytes) }}</span
                >
                · {{ job.report.elapsedMillis }} ms
                <details v-if="job.report.sha256">
                    <summary>查看样本和摘要</summary>
                    <code>{{ job.report.sample }}</code><br /><code
                        >SHA-256 {{ job.report.sha256 }}</code
                    >
                </details>
            </div>
            <div v-else>
                {{ job.waiting ? "等待指定 Worker 领取" : "正在验证样本…" }}
            </div>
        </article>
    </section>
</template>

<style scoped>
.probe {
    margin: 1.25rem 0;
    border-top: 1px solid var(--line);
    overflow-wrap: anywhere;
}
header,
.controls {
    display: flex;
    gap: 0.75rem;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
}
.controls {
    align-items: end;
}
label {
    display: grid;
    gap: 0.25rem;
    flex: 1 1 14rem;
    min-width: 0;
}
select {
    width: 100%;
    min-width: 0;
}
article {
    padding: 0.65rem 0;
    border-top: 1px solid var(--line);
}
article div,
details {
    margin-top: 0.35rem;
}
</style>
