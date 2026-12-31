<script setup lang="ts">
import { nextTick, ref } from "vue";
import {
    readNetworkCatalog,
    saveNetworkCatalog,
    type NetworkCatalog,
} from "../api/networkCatalog";
import { requestErrorCode, revisionConflict } from "../api/request";
import { catalogPayload } from "../utils/networkCatalog";
import AdminFormDialog from "./AdminFormDialog.vue";
import MirrorFallbackList from "./MirrorFallbackList.vue";
import LineListField from "./LineListField.vue";

const emit = defineEmits<{ saved: [catalog: NetworkCatalog] }>();
const registriesSection = ref<HTMLElement>();
const mirrorsSection = ref<HTMLElement>();
const proxySection = ref<HTMLElement>();
function focusSection(section?: HTMLElement) {
    section?.focus({ preventScroll: true });
    section?.scrollIntoView({ block: "start" });
}
const visible = ref(false);
const draft = ref<NetworkCatalog>();
const busy = ref(false);
const error = ref("");
const conflicted = ref(false);

function close() {
    visible.value = false;
    draft.value = undefined;
}

function open() {
    if (visible.value || busy.value) return;
    visible.value = true;
    return reload();
}

async function reload() {
    if (!visible.value || busy.value) return;
    error.value = "";
    busy.value = true;
    try {
        const value = await readNetworkCatalog();
        if (!value) throw new Error("平台没有返回仓库与代理配置。");
        draft.value = value;
        conflicted.value = false;
    } catch (e) {
        error.value =
            e instanceof Error ? e.message : "无法读取仓库与代理配置。";
    } finally {
        busy.value = false;
    }
}

function updateRegistries(value: string) {
    if (draft.value)
        draft.value.registries = value
            .split("\n")
            .map((v) => v.trim())
            .filter(Boolean);
}
function addMirror() {
    draft.value?.mirrors.push({
        id: "",
        host: "",
        fallbacks: [],
        authHost: null,
        cdnHost: null,
    });
}
function addProxy() {
    draft.value?.proxies.push({ id: "", url: "" });
}
async function save() {
    const value = draft.value;
    if (!visible.value || busy.value || !value?.managed || conflicted.value)
        return;
    busy.value = true;
    error.value = "";
    try {
        const updated = await saveNetworkCatalog(catalogPayload(value));
        if (!updated) throw new Error("未返回已保存的配置，请重新加载确认。");
        close();
        emit("saved", updated);
    } catch (e) {
        const code = requestErrorCode(e);
        conflicted.value = code === "0040162" || (!code && revisionConflict(e));
        error.value = conflicted.value
            ? "其他管理员已更新配置。当前输入已保留，请先复制改动，再重新加载最新修订。"
            : e instanceof Error
              ? e.message
              : "保存仓库与代理配置失败。";
    } finally {
        busy.value = false;
    }
}
async function openProxy() {
    await open();
    await nextTick();
    focusSection(proxySection.value);
}
defineExpose({ open, openProxy, visible });
</script>
<template>
    <AdminFormDialog
        :model-value="visible"
        @update:model-value="close"
        title="管理仓库与代理"
        :busy="busy"
        wide
    >
        <form class="catalog-form" autocomplete="off" @submit.prevent="save">
            <template v-if="draft">
                <p v-if="draft.managed" class="muted">
                    修订 {{ draft.revision }} · 保存后更新平台和 Worker
                    的可用来源。六类网络出口仍在「服务连接与代理」中选择并保存。
                </p>
                <p v-else class="muted">
                    当前部署未启用在线管理。以下配置只读，代理地址已隐藏。
                </p>
                <div
                    class="catalog-links"
                    role="group"
                    aria-label="跳转到配置项"
                >
                    <button
                        type="button"
                        class="secondary"
                        @click="focusSection(registriesSection)"
                    >
                        预热仓库
                    </button>
                    <button
                        type="button"
                        class="secondary"
                        @click="focusSection(mirrorsSection)"
                    >
                        镜像站与备用站
                    </button>
                    <button
                        type="button"
                        class="secondary"
                        @click="focusSection(proxySection)"
                    >
                        HTTP 代理
                    </button>
                </div>
                <fieldset :disabled="busy || !draft.managed">
                    <legend tabindex="-1" ref="registriesSection">
                        手动预热
                    </legend>
                    <p>
                        填写允许预热的仓库主机名，可附端口。至少保留一个仓库。预热指定镜像站时，主站和备用站都要列在这里。
                    </p>
                    <LineListField
                        label="预热仓库"
                        :model-value="draft.registries.join('\n')"
                        @update:model-value="updateRegistries"
                        :disabled="busy || !draft.managed"
                        placeholder="registry.example.org"
                        :max-rows="128"
                        :maxlength="259"
                        required
                    />
                </fieldset>
                <fieldset :disabled="busy || !draft.managed">
                    <legend tabindex="-1" ref="mirrorsSection">
                        镜像站与自动故障切换
                    </legend>
                    <p>
                        填写小写域名，省略协议和路径。每个主站可选最多 8
                        个备用站。临时网络故障时按顺序尝试，跳过其他站点自己的备用列表。查询完整标签列表的站点在「工具目录
                        → 配置版本目录」中选择。
                    </p>
                    <div
                        v-for="(mirror, i) in draft.mirrors"
                        :key="i"
                        class="entry"
                    >
                        <label
                            >镜像站标识<input
                                v-model.trim="mirror.id"
                                required
                                maxlength="64"
                                placeholder="edge"
                                spellcheck="false"
                        /></label>
                        <label
                            >主机域名<input
                                v-model.trim="mirror.host"
                                required
                                maxlength="253"
                                placeholder="mirror.example.org"
                                spellcheck="false"
                        /></label>
                        <label
                            >匿名认证域名（可选）<input
                                v-model.trim="mirror.authHost"
                                maxlength="253"
                                placeholder="auth.example.org"
                                spellcheck="false"
                        /></label>
                        <label
                            >下载 CDN 域名（可选）<input
                                v-model.trim="mirror.cdnHost"
                                maxlength="253"
                                placeholder="cdn.example.org"
                                spellcheck="false"
                        /></label>
                        <MirrorFallbackList
                            :mirror="mirror"
                            :mirrors="draft.mirrors"
                            :managed="draft.managed"
                            :busy="busy"
                            @update="mirror.fallbacks = $event"
                        />
                        <button
                            v-if="draft.managed"
                            type="button"
                            class="secondary"
                            @click="draft.mirrors.splice(i, 1)"
                        >
                            移除镜像站
                        </button>
                    </div>
                    <p v-if="!draft.mirrors.length" class="muted">暂无镜像站</p>
                    <button
                        v-if="draft.managed"
                        type="button"
                        class="secondary"
                        :disabled="draft.mirrors.length >= 128"
                        @click="addMirror"
                    >
                        添加镜像站
                    </button>
                </fieldset>
                <fieldset :disabled="busy || !draft.managed">
                    <legend tabindex="-1" ref="proxySection">HTTP 代理</legend>
                    <p>
                        Git、GitHub、工具版本目录、编译依赖和外部套件源可分别选用代理。Docker
                        引擎代理需在宿主机设置。仅填写
                        http://主机:端口，不要包含账号、密码或路径。
                    </p>
                    <div
                        v-for="(proxy, i) in draft.proxies"
                        :key="i"
                        class="entry"
                    >
                        <label
                            >代理标识<input
                                v-model.trim="proxy.id"
                                maxlength="64"
                                required
                                placeholder="gateway"
                                spellcheck="false"
                        /></label>
                        <label v-if="draft.managed"
                            >代理地址<input
                                v-model.trim="proxy.url"
                                required
                                type="url"
                                maxlength="266"
                                spellcheck="false"
                                placeholder="http://proxy.example.org:3128"
                        /></label>
                        <button
                            v-if="draft.managed"
                            type="button"
                            class="secondary"
                            @click="draft.proxies.splice(i, 1)"
                        >
                            移除代理
                        </button>
                    </div>
                    <p v-if="!draft.proxies.length" class="muted">暂无代理</p>
                    <button
                        v-if="draft.managed"
                        type="button"
                        class="secondary"
                        :disabled="draft.proxies.length >= 128"
                        @click="addProxy"
                    >
                        添加代理
                    </button>
                </fieldset>
            </template>
            <div class="catalog-footer">
                <p v-if="busy" role="status">正在处理配置…</p>
                <p v-if="error" role="alert" class="error">{{ error }}</p>
                <div class="actions">
                    <button
                        type="button"
                        class="secondary"
                        :disabled="busy"
                        @click="reload"
                    >
                        重新加载
                    </button>
                    <button
                        v-if="draft?.managed"
                        type="submit"
                        :disabled="busy || conflicted"
                    >
                        保存仓库与代理
                    </button>
                </div>
            </div>
        </form>
    </AdminFormDialog>
</template>
<style scoped>
.catalog-form {
    display: grid;
    gap: 1rem;
    overflow-wrap: anywhere;
}
.catalog-form p {
    line-height: 1.55;
    margin: 0;
}
fieldset {
    min-width: 0;
    padding: 0;
    margin: 0;
    border: 0;
    display: grid;
    gap: 0.75rem;
}
legend {
    font-size: 1rem;
    font-weight: 700;
    padding: 0;
    margin-bottom: 0.5rem;
}
.entry {
    display: grid;
    gap: 0.75rem;
    align-items: end;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    padding: 0.8rem;
    border-radius: 8px;
    background: #f4f9f9;
}
.entry label {
    display: grid;
    min-width: 0;
    gap: 0.35rem;
    font-size: 0.9rem;
}
.entry select {
    width: 100%;
    min-width: 0;
}
.entry button,
fieldset > button {
    justify-self: start;
}
.catalog-footer {
    position: sticky;
    bottom: -1rem;
    background: #fff;
    padding-top: 0.75rem;
    padding-bottom: 0.5rem;
    border-top: 1px solid #dce8e8;
    display: grid;
    gap: 0.5rem;
}
.actions,
.catalog-links {
    display: flex;
    flex-wrap: wrap;
    gap: 0.5rem;
}
.actions {
    justify-content: flex-end;
}
@media (max-width: 800px) {
    .entry {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
}
@media (max-width: 550px) {
    .entry {
        grid-template-columns: minmax(0, 1fr);
    }
}
</style>
