<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import {
    listTrustedBindings,
    type TrustedBinding,
} from "../api/trustedBindings";

const rows = ref<TrustedBinding[]>([]);
const busy = ref(false);
const error = ref("");
const filter = ref("");
const phase = { build: "构建", verify: "校验", upgrade: "升级" };
const protocol = {
    MIGRATION: "数据库迁移",
    POSTGRES: "PostgreSQL",
    HTTP: "HTTP 业务演练",
};
const source = { BASELINE: "升级迁入", OPERATOR: "部署追加" };
const matches = computed(() => {
    const query = filter.value.trim().toLowerCase();
    return rows.value.filter((item) =>
        [
            item.packageId,
            item.rule,
            item.platform,
            phase[item.phase],
            protocol[item.protocol],
            source[item.source],
        ].some((field) => field.toLowerCase().includes(query)),
    );
});

async function refresh() {
    if (busy.value) return;
    error.value = "";
    busy.value = true;
    try {
        const data = await listTrustedBindings();
        if (!data) throw new Error("未取得受信绑定列表。");
        rows.value = data;
    } catch (reason) {
        rows.value = [];
        error.value =
            reason instanceof Error ? reason.message : "读取失败，请重试。";
    } finally {
        busy.value = false;
    }
}
onMounted(refresh);
</script>

<template>
    <section class="card bindings" :aria-busy="busy">
        <div class="toolbar">
            <h2>
                受信绑定
                <small v-if="!error && !busy"
                    >· {{ matches.length }} / {{ rows.length }}</small
                >
            </h2>
            <input
                v-model="filter"
                type="search"
                placeholder="套件 ID、规则、平台或来源"
                aria-label="筛选受信绑定"
            />
            <button class="secondary" :disabled="busy" @click="refresh">
                {{ busy ? "读取中…" : "刷新" }}
            </button>
        </div>
        <p>
            这里列出平台启动时加载的附加验收要求。新项目可在「验收模板」复用检查，修改项目策略会保留这里的强制检查。
        </p>
        <p v-if="error" role="alert">{{ error }}</p>
        <p v-else-if="!busy && !rows.length" role="status">
            当前没有按套件 ID 绑定的附加要求。项目验收策略仍会执行。
        </p>
        <p v-else-if="!busy && !matches.length" role="status">
            没有符合筛选条件的规则。
        </p>
        <div v-else-if="matches.length" class="scroll">
            <table>
                <thead>
                    <tr>
                        <th>套件 ID</th>
                        <th>验收能力</th>
                        <th>规则</th>
                        <th>执行阶段</th>
                        <th>目标平台</th>
                        <th>来源</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="row in matches" :key="row.packageId">
                        <td>
                            <strong>{{ row.packageId }}</strong>
                        </td>
                        <td>{{ protocol[row.protocol] }}</td>
                        <td>
                            <code>{{ row.rule }}</code>
                        </td>
                        <td>{{ phase[row.phase] }}</td>
                        <td>{{ row.platform }}</td>
                        <td>{{ source[row.source] }}</td>
                    </tr>
                </tbody>
            </table>
        </div>
    </section>
</template>

<style scoped>
.bindings {
    min-width: 0;
}
.toolbar {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 0.75rem;
}
h2 {
    margin: 0 auto 0 0;
}
small,
p {
    color: #536d78;
}
input {
    width: min(100%, 19rem);
}
.scroll {
    overflow-x: auto;
}
table {
    width: 100%;
    border-collapse: collapse;
    text-align: left;
}
th,
td {
    padding: 0.9rem;
    border-bottom: 1px solid #dae6e7;
    white-space: nowrap;
}
th {
    background: #f1f6f6;
}
[role="alert"] {
    color: #a92b38;
}
</style>
