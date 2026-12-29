<script setup lang="ts">
import SuggestedChecks from "../components/SuggestedChecks.vue";
import TrustedBindingsPanel from "../components/TrustedBindingsPanel.vue";
import RefreshInterval from "../components/RefreshInterval.vue";
import { onMounted, ref, watch } from "vue";
import AcceptanceTemplatesPanel from "../components/AcceptanceTemplatesPanel.vue";
import AutoAcceptancePolicy from "../components/AutoAcceptancePolicy.vue";
import AutoAcceptanceReport from "../components/AutoAcceptanceReport.vue";
import { useAutoAcceptance } from "../utils/useAutoAcceptance";
import { statusLabels } from "../utils/autoAcceptance";
import { formatDateTime } from "../utils/dateTime";

const props = defineProps<{ initialProjectId?: string }>();
const emit = defineEmits<{
    track: [project: string, run: string];
    bindingDirty: [value: boolean];
}>();
const {
    interval,
    current,
    reference,
    useTemplate,
    restore,
    detach,
    paused,
    projects,
    projectId,
    overview,
    screen,
    draft,
    preview,
    selectedId,
    selected,
    pending,
    error,
    notice,
    dirty,
    busy,
    running,
    problem,
    canRun,
    select,
    refresh,
    reload,
    changeProject,
    reset,
    save,
    generate,
    adopt,
    run,
} = useAutoAcceptance(props.initialProjectId);
function track(runId: string) {
    emit("track", projectId.value, runId);
}
function runLatest() {
    return run(overview.value?.artifact?.id);
}
const templatesOpened = ref(false);
const bindingsOpened = ref(false);
const bindingDirty = ref(false);
function recordBindingChanges(value: boolean) {
    bindingDirty.value = value;
    emit("bindingDirty", value);
}
const templateDirty = ref(false);
const revisionToRestore = ref(0);
function recordUnsaved(changed: boolean) {
    templateDirty.value = changed;
}
watch(screen, (active) => {
    if (active === "templates") templatesOpened.value = true;
    if (active === "bindings") bindingsOpened.value = true;
});
watch(overview, () => {
    revisionToRestore.value = 0;
});
function loadHistory() {
    const entry = overview.value?.history?.find(
        (row) => row.revision === revisionToRestore.value,
    );
    if (entry) return restore(entry);
}
onMounted(refresh);
</script>

<template>
    <section class="card auto-head">
        <div class="toolbar">
            <label
                >项目与流水线
                <select
                    :value="projectId"
                    :disabled="busy || !projects.length"
                    @change="changeProject"
                >
                    <option v-if="!projectId" value="" disabled>
                        选择项目
                    </option>
                    <option
                        v-for="item in projects"
                        :key="item.id"
                        :value="item.id"
                    >
                        {{ item.parentName ? item.parentName + " / " : ""
                        }}{{ item.name }}
                    </option>
                </select>
            </label>
            <div class="row-actions">
                <RefreshInterval v-model="interval" />
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="reload"
                >
                    刷新
                </button>
                <button
                    v-if="screen !== 'templates' && screen !== 'bindings'"
                    type="button"
                    class="secondary"
                    :disabled="
                        busy ||
                        !overview?.artifact ||
                        !overview.available ||
                        !!problem
                    "
                    @click="generate"
                >
                    预览计划
                </button>
                <button
                    v-if="screen !== 'templates' && screen !== 'bindings'"
                    type="button"
                    :disabled="!canRun || !overview?.artifact"
                    @click="runLatest"
                >
                    {{ running ? "验收中" : "验收最新包" }}
                </button>
            </div>
        </div>
        <p v-if="pending" role="status">{{ pending }}</p>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="notice" class="notice" role="status">{{ notice }}</p>
        <p v-if="!busy && !projects.length && !error" class="empty">
            暂无可验收的项目。可先管理验收模板和受信绑定，创建流水线后再配置项目策略。
        </p>
        <template v-if="overview">
            <div class="context">
                <strong v-if="overview.artifact"
                    >{{ overview.artifact.packageId }} ·
                    {{ overview.artifact.version }}</strong
                >
                <span v-else
                    >暂无可用安装包。<template v-if="overview.available"
                        >可以提前保存策略。</template
                    ></span
                >
                <span>策略修订 {{ overview.revision }}</span>
                <span v-if="current?.templateId"
                    >基于 {{ current.templateName }} · 模板修订
                    {{ current.templateRevision }}</span
                >
                <span>{{
                    overview.policy.mode === "REQUIRED"
                        ? "要求启动和重启"
                        : "自动识别"
                }}</span>
                <span v-if="overview.policy.requireBaseline"
                    >要求已发布旧版</span
                >
                <span v-if="overview.policy.ai">AI 已启用</span>
            </div>
            <p v-if="!overview.available" class="warn">
                本机验收工具未就绪，请检查部署。仍可查看历史报告和策略，暂时无法预览、保存或执行验收。
            </p>
            <p v-else>
                流水线的「校验套件」节点按项目策略执行验收。手动验收使用隔离环境，不安装到群晖，也不会触发审批或发布。
            </p>
            <p v-if="dirty && overview.available" class="warn">
                草稿尚未保存。可以预览草稿，保存或放弃后再执行验收。
            </p>
            <p v-if="problem" class="error" role="alert">{{ problem }}</p>
        </template>
    </section>
    <section class="card auto-content">
        <div class="row-actions tabs">
            <button
                v-if="overview"
                type="button"
                class="secondary"
                :aria-pressed="screen === 'reports'"
                @click="select('reports')"
            >
                验收报告 · {{ overview.reports.length }}
            </button>
            <button
                v-if="overview"
                type="button"
                class="secondary"
                :aria-pressed="screen === 'policy'"
                @click="select('policy')"
            >
                验收策略{{ dirty ? " · 未保存" : "" }}
            </button>
            <button
                type="button"
                class="secondary"
                :aria-pressed="screen === 'templates'"
                @click="select('templates')"
            >
                验收模板{{ templateDirty ? " · 未保存" : "" }}
            </button>
            <button
                type="button"
                class="secondary"
                :aria-pressed="screen === 'bindings'"
                @click="select('bindings')"
            >
                受信绑定{{ bindingDirty ? " · 未保存" : "" }}
            </button>
            <button
                v-if="preview"
                type="button"
                class="secondary"
                :aria-pressed="screen === 'preview'"
                @click="select('preview')"
            >
                计划预览
            </button>
        </div>
        <TrustedBindingsPanel
            v-if="bindingsOpened"
            v-show="screen === 'bindings'"
            @dirty="recordBindingChanges"
        />
        <AcceptanceTemplatesPanel
            v-if="templatesOpened"
            v-show="screen === 'templates'"
            :project-draft="overview ? draft : undefined"
            :project-id="projectId"
            :revision="overview?.revision"
            :artifact="overview?.available ? overview.artifact : null"
            :disabled="busy"
            @apply="useTemplate"
            @dirty="recordUnsaved"
        />
        <template v-if="overview && screen === 'policy'">
            <fieldset class="editor" :disabled="busy">
                <div class="row-actions">
                    <span v-if="reference"
                        >草稿引用 {{ reference.name }} · 修订
                        {{ reference.revision }}，允许修改参数并增加检查。</span
                    >
                    <button
                        type="button"
                        class="secondary"
                        @click="select('templates')"
                    >
                        选择验收模板
                    </button>
                    <button
                        v-if="reference"
                        type="button"
                        class="secondary"
                        @click="detach"
                    >
                        解除引用
                    </button>
                </div>
                <div
                    v-if="(overview.history?.length ?? 0) > 1"
                    class="row-actions"
                >
                    <label class="history"
                        >历史策略
                        <select v-model="revisionToRestore">
                            <option :value="0">选择项目历史修订</option>
                            <option
                                v-for="row in overview.history?.slice(1)"
                                :key="row.revision"
                                :value="row.revision"
                            >
                                修订 {{ row.revision }} ·
                                {{
                                    row.templateName
                                        ? row.templateName +
                                          " v" +
                                          row.templateRevision
                                        : "独立策略"
                                }}
                                · {{ row.actor }} ·
                                {{ formatDateTime(row.createdAt) }}
                            </option>
                        </select>
                    </label>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="!revisionToRestore"
                        @click="loadHistory"
                    >
                        载入历史策略
                    </button>
                </div>
                <SuggestedChecks
                    :key="projectId"
                    :project-id="projectId"
                    :disabled="busy"
                    v-model="draft"
                />
                <AutoAcceptancePolicy
                    v-model="draft"
                    :providers="overview.providers"
                />
                <p v-if="running">验收正在执行，结束后可保存策略。</p>
                <p v-if="problem" class="error">{{ problem }}</p>
                <div class="row-actions save">
                    <button
                        type="button"
                        :disabled="
                            !overview.available ||
                            running ||
                            !dirty ||
                            !!problem
                        "
                        @click="save"
                    >
                        保存策略
                    </button>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="!dirty"
                        @click="reset"
                    >
                        放弃修改
                    </button>
                </div>
            </fieldset>
        </template>
        <template
            v-else-if="
                overview && (screen === 'reports' || screen === 'preview')
            "
        >
            <label
                v-if="screen === 'reports' && overview.reports.length"
                class="history"
                >报告记录（北京时间）
                <select v-model="selectedId" :disabled="busy">
                    <option
                        v-for="item in overview.reports"
                        :key="item.id"
                        :value="item.id"
                    >
                        {{ formatDateTime(item.createdAt) }} ·
                        {{
                            item.report?.version ||
                            (item.runId ? "流水线" : "手动验收")
                        }}
                        · {{ statusLabels[item.status] }}
                    </option>
                </select>
            </label>
            <AutoAcceptanceReport
                :auto-refresh="!!interval && !paused"
                v-if="selected"
                :key="selected.id"
                :entry="selected"
                :preview="screen === 'preview'"
                :current-revision="overview.revision"
                :busy="busy"
                :can-run="canRun"
                @track="track"
                @adopt="adopt"
                @rerun="run"
            />
            <div v-else class="empty">
                <h2>还没有验收报告</h2>
                <p>可以先配置必测项，或用最新安装包预览自动生成的计划。</p>
                <button
                    type="button"
                    class="secondary"
                    @click="select('policy')"
                >
                    配置验收策略
                </button>
            </div>
        </template>
    </section>
</template>
<style scoped>
.auto-head,
.auto-content {
    font-size: 14px;
    overflow-wrap: anywhere;
}
.toolbar,
.context {
    display: flex;
    align-items: end;
    justify-content: space-between;
    gap: 10px 20px;
    flex-wrap: wrap;
}
.toolbar label,
.history {
    flex: 1 1 320px;
    display: grid;
    gap: 6px;
    min-width: 0;
    max-width: 35rem;
}
.context {
    justify-content: flex-start;
    color: #526779;
    align-items: center;
    margin-top: 16px;
}
.context strong {
    color: var(--admin-ink);
}
.auto-head p {
    margin: 8px 0 0;
}
.auto-head .notice {
    color: #12674e;
}
.auto-head .warn {
    color: #88500a;
}
.tabs {
    padding-bottom: 14px;
    border-bottom: 1px solid var(--admin-border);
    margin-bottom: 18px;
}
.tabs button[aria-pressed="true"] {
    background: #dff3ef;
    color: #0b5650;
    border-color: #409088;
}
.editor {
    border: 0;
    min-width: 0;
    margin: 0;
    padding: 0;
}
.save {
    margin-top: 18px;
    padding-top: 16px;
    border-top: 1px solid var(--admin-border);
}
.history {
    margin-bottom: 18px;
}
</style>
