<script setup>
import { ref, onMounted } from "vue";
import { request } from "../api/request";
import UpstreamPreview from "../components/UpstreamPreview.vue";

const user = ref(null),
    username = ref("admin"),
    password = ref(""),
    items = ref([]),
    error = ref(""),
    busy = ref(false),
    selected = ref(null);
const history = ref(null);

function showHistory(item) {
    run(async () => {
        history.value = null;
        const events = await request(
            "/api/admin/packages/" +
                encodeURIComponent(item.id) +
                "/publication-history",
        );
        history.value = {
            name: item.display_name || item.package_id,
            version: item.version,
            events: events ?? [],
        };
    });
}

function closeHistory() {
    history.value = null;
}

async function refresh() {
    items.value = await request("/api/admin/packages");
}
async function run(fn) {
    busy.value = true;
    error.value = "";
    try {
        await fn();
    } catch (e) {
        error.value = e.message;
    } finally {
        busy.value = false;
    }
}
function login() {
    run(async () => {
        await request("/api/login", {
            method: "POST",
            body: new URLSearchParams({
                username: username.value,
                password: password.value,
            }),
        });
        password.value = "";
        user.value = await request("/api/admin/me");
        await refresh();
    });
}
function choose(e) {
    selected.value = e.target.files[0];
}
function upload() {
    run(async () => {
        if (!selected.value) throw new Error("请选择 SPK 文件");
        const form = new FormData();
        form.append("file", selected.value);
        await request("/api/admin/packages", { method: "POST", body: form });
        await refresh();
    });
}
function publish(item) {
    run(async () => {
        await request("/api/admin/packages/" + item.id + "/publish", {
            method: "POST",
        });
        closeHistory();
        await refresh();
    });
}
function withdraw(item) {
    run(async () => {
        await request("/api/admin/packages/" + item.id + "/withdraw", {
            method: "POST",
        });
        closeHistory();
        await refresh();
    });
}
onMounted(() =>
    run(async () => {
        try {
            user.value = await request("/api/admin/me");
            await refresh();
        } catch {
            user.value = null;
        }
    }),
);
function stateLabel(state) {
    return (
        { DRAFT: "草稿", PUBLISHED: "已发布", WITHDRAWN: "已撤回" }[state] ||
        state
    );
}
</script>

<template>
    <div class="shell">
        <aside>
            <div class="brand">SPK<span>工作台</span></div>
            <p>构建 · 管理 · 分发</p>
            <nav>套件管理</nav>
            <small>目标机型 DS920+<br />DSM 版本待配置</small>
        </aside>
        <main>
            <header>
                <div>
                    <label>PACKAGE REGISTRY</label>
                    <h1>套件管理</h1>
                    <p>将验证过的应用发布到你的私人套件源。</p>
                </div>
                <a href="#">返回套件目录</a>
            </header>
            <p v-if="error" class="error">{{ error }}</p>
            <form v-if="!user" @submit.prevent="login" class="card login">
                <h2>管理员登录</h2>
                <label
                    >账号<input
                        v-model="username"
                        autocomplete="username" /></label
                ><label
                    >密码<input
                        type="password"
                        v-model="password"
                        autocomplete="current-password" /></label
                ><button :disabled="busy">登录工作台</button>
            </form>
            <template v-else
                ><section class="card uploader">
                    <div>
                        <h2>上传安装包</h2>
                        <p>读取版本和架构，校验通过后保存为草稿。</p>
                    </div>
                    <input type="file" accept=".spk" @change="choose" /><button
                        @click="upload"
                        :disabled="busy"
                    >
                        上传并检查
                    </button>
                </section>
                <section class="card">
                    <div class="section-head">
                        <h2>安装包</h2>
                        <span>{{ items.length }} 个版本</span>
                    </div>
                    <p v-if="!items.length" class="empty">
                        还没有安装包，上传第一个 SPK 开始管理。
                    </p>
                    <table v-else>
                        <thead>
                            <tr>
                                <th>套件 / 版本</th>
                                <th>架构</th>
                                <th>状态</th>
                                <th>操作</th>
                            </tr>
                        </thead>
                        <tbody>
                            <tr v-for="item in items" :key="item.id">
                                <td>
                                    <strong>{{
                                        item.display_name
                                    }}</strong><small
                                        >{{ item.package_id }} ·
                                        {{ item.version }}</small
                                    >
                                </td>
                                <td>{{ item.arch }}</td>
                                <td>{{ stateLabel(item.state) }}</td>
                                <td>
                                    <button
                                        v-if="item.state !== 'PUBLISHED'"
                                        @click="publish(item)"
                                        :disabled="busy"
                                    >
                                        发布</button
                                    ><button
                                        v-else
                                        @click="withdraw(item)"
                                        :disabled="busy"
                                        class="secondary"
                                    >
                                        撤回</button
                                    ><a
                                        v-if="item.state === 'PUBLISHED'"
                                        :href="'/downloads/' + item.id + '.spk'"
                                        >下载</a
                                    >
                                    <button
                                        type="button"
                                        class="secondary history-button"
                                        :disabled="busy"
                                        @click="showHistory(item)"
                                    >
                                        发布记录
                                    </button>
                                </td>
                            </tr>
                        </tbody>
                    </table>
                </section>
                <section
                    v-if="history"
                    class="card"
                    aria-labelledby="history-title"
                >
                    <div class="section-head">
                        <h2 id="history-title">
                            {{ history.name }} {{ history.version }} 的发布记录
                        </h2>
                        <button
                            type="button"
                            class="secondary"
                            @click="closeHistory"
                        >
                            关闭
                        </button>
                    </div>
                    <p v-if="!history.events.length">暂无状态变更记录。</p>
                    <table v-else>
                        <thead>
                            <tr>
                                <th>状态变更</th>
                                <th>操作人</th>
                                <th>时间（UTC）</th>
                            </tr>
                        </thead>
                        <tbody>
                            <tr
                                v-for="(event, index) in history.events"
                                :key="index"
                            >
                                <td>
                                    {{ stateLabel(event.previousState) }} →
                                    {{ stateLabel(event.newState) }}
                                </td>
                                <td>{{ event.actor }}</td>
                                <td>
                                    <time :datetime="event.occurredAt">{{
                                        event.occurredAt
                                    }}</time>
                                </td>
                            </tr>
                        </tbody>
                    </table>
                </section>
                <UpstreamPreview />
            </template>
        </main>
    </div>
</template>

<style scoped>
.history-button {
    margin-left: 10px;
}
</style>
