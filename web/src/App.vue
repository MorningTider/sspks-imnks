<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from "vue";
import AdminConfirmDialog from "./components/AdminConfirmDialog.vue";
import PlatformSelectMenu from "./components/PlatformSelectMenu.vue";
import AdminPage from "./pages/AdminPage.vue";
import CatalogPage from "./pages/CatalogPage.vue";

import { readTerminalId, isTerminalRoute } from "./utils/terminalRoute";

const hash = ref(window.location.hash);
const terminalDeviceId = computed(() => readTerminalId(hash.value));
const isAdmin = computed(
    () => hash.value === "#admin" || !!terminalDeviceId.value,
);

function syncPage() {
    hash.value = window.location.hash;
}

onMounted(() => window.addEventListener("hashchange", syncPage));
onUnmounted(() => window.removeEventListener("hashchange", syncPage));
</script>

<template>
    <AdminPage
        v-if="isAdmin"
        :key="terminalDeviceId"
        :terminal-device-id="terminalDeviceId"
    />
    <p v-else-if="isTerminalRoute(hash)" role="alert" class="error">
        终端地址无效，请从<a href="#admin">工作台</a>重新打开设备。
    </p>
    <CatalogPage v-else />
    <AdminConfirmDialog v-if="isAdmin" />
    <PlatformSelectMenu />
</template>
