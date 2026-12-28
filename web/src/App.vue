<script setup lang="ts">
import { onMounted, onUnmounted, ref } from "vue";
import AdminConfirmDialog from "./components/AdminConfirmDialog.vue";
import PlatformSelectMenu from "./components/PlatformSelectMenu.vue";
import AdminPage from "./pages/AdminPage.vue";
import CatalogPage from "./pages/CatalogPage.vue";

const isAdmin = ref(window.location.hash === "#admin");

function syncPage() {
    isAdmin.value = window.location.hash === "#admin";
}

onMounted(() => window.addEventListener("hashchange", syncPage));
onUnmounted(() => window.removeEventListener("hashchange", syncPage));
</script>

<template>
    <AdminPage v-if="isAdmin" />
    <CatalogPage v-else />
    <AdminConfirmDialog v-if="isAdmin" />
    <PlatformSelectMenu />
</template>
