<script setup lang="ts">
import type { InventoryProfile } from "../utils/targetProfile";

const props = defineProps<{ profiles?: InventoryProfile[] }>();
const emit = defineEmits<{ select: [profile: InventoryProfile] }>();

function fill(event: Event) {
    const select = event.target as HTMLSelectElement;
    const profile = props.profiles?.[select.selectedIndex - 1];
    select.selectedIndex = 0;
    if (profile) emit("select", profile);
}
</script>

<template>
    <label v-if="profiles?.length"
        >从已同步设备填入
        <select @change="fill">
            <option value="" disabled selected>选择机型与固件</option>
            <option v-for="p in profiles" :key="p.model + '@' + p.firmware">
                {{ p.model }} · DSM {{ p.firmware }}
            </option>
        </select></label
    >
</template>
