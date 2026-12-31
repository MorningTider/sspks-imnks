<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from "vue";
import {
    workGroups,
    configurationGroups,
    filterMenu,
    menuGroups,
} from "../utils/adminNavigation";

const props = defineProps<{ section: string; menuVisible: boolean }>();
const emit = defineEmits<{ select: [id: string] }>();
const selected = computed(
    () =>
        menuGroups.find((group) =>
            group.items.some((item) => item.id === props.section),
        )?.title,
);
const expanded = ref(selected.value);
const query = ref("");
const filter = ref<HTMLInputElement>();
const nav = ref<HTMLElement>();
const searching = computed(() => !!query.value.trim());
const groups = computed(() =>
    [
        { title: "工作台", groups: filterMenu(workGroups, query.value) },
        { title: "设置", groups: filterMenu(configurationGroups, query.value) },
    ].filter((area) => area.groups.length),
);

function clearFilter() {
    query.value = "";
    expanded.value = selected.value;
    filter.value?.focus();
}

async function toggle(title: string) {
    expanded.value = expanded.value === title ? undefined : title;
    if (!expanded.value) return;
    await nextTick();
    const category = nav.value?.querySelector(
        '.group-toggle[aria-expanded="true"]',
    )?.parentElement;
    category?.scrollIntoView({ block: "nearest" });
}

function choose(id: string) {
    if (id === props.section) {
        query.value = "";
        expanded.value = selected.value;
    }
    emit("select", id);
}

function openResult(event: KeyboardEvent) {
    if (event.isComposing || !searching.value) return;
    // 阻止本次回车同时触发新页面或确认框的自动聚焦按钮。
    event.preventDefault();
    const results = groups.value.flatMap((area) =>
        area.groups.flatMap((group) => group.items),
    );
    if (results.length === 1) choose(results[0].id);
    else
        nav.value
            ?.querySelector<HTMLButtonElement>(".nav-children .nav-item")
            ?.focus();
}

function revealCurrent() {
    const link = nav.value?.querySelector<HTMLButtonElement>(
        '[aria-current="page"]',
    );
    if (link?.offsetHeight) link.scrollIntoView({ block: "nearest" });
}

onMounted(revealCurrent);
watch(() => props.menuVisible, revealCurrent, { flush: "post" });
watch(
    () => props.section,
    async () => {
        query.value = "";
        expanded.value = selected.value;
        await nextTick();
        revealCurrent();
    },
);
</script>

<template>
    <nav ref="nav" class="admin-nav sections" aria-label="管理功能">
        <div class="menu-search">
            <svg viewBox="0 0 24 24" aria-hidden="true">
                <circle cx="10" cy="10" r="6.5" />
                <path d="m15 15 6 6" />
            </svg>
            <input
                ref="filter"
                v-model="query"
                aria-label="搜索菜单"
                placeholder="搜索菜单"
                type="search"
                autocomplete="off"
                @keydown.esc="clearFilter"
                @keydown.enter="openResult"
            />
            <button
                v-if="query"
                type="button"
                class="nav-item clear"
                aria-label="清空搜索"
                @click="clearFilter"
            >
                <svg viewBox="0 0 24 24" aria-hidden="true">
                    <path d="m6 6 12 12 M6 18 18 6" />
                </svg>
            </button>
        </div>
        <div class="menu-scroll" :key="searching ? 'results' : 'menu'">
            <div v-for="area in groups" :key="area.title" class="area">
                <p class="area-label">{{ area.title }}</p>
                <div
                    v-for="group in area.groups"
                    :key="group.title"
                    class="category"
                >
                    <div v-if="searching" class="group-result">
                        {{ group.title }}
                    </div>
                    <button
                        v-else
                        class="nav-item group-toggle"
                        type="button"
                        :class="{ selected: group.title === selected }"
                        :aria-expanded="group.title === expanded"
                        :aria-controls="'group-' + group.items[0].id"
                        @click="toggle(group.title)"
                    >
                        <svg viewBox="0 0 24 24" aria-hidden="true">
                            <path :d="group.icon" />
                        </svg>
                        {{ group.title }}
                        <svg
                            class="arrow"
                            viewBox="0 0 24 24"
                            aria-hidden="true"
                        >
                            <path d="m9 5 7 7-7 7" />
                        </svg>
                    </button>
                    <div
                        v-show="searching || group.title === expanded"
                        :id="'group-' + group.items[0].id"
                        class="nav-children"
                    >
                        <button
                            v-for="item in group.items"
                            :key="item.id"
                            type="button"
                            class="nav-item"
                            :aria-current="
                                section === item.id ? 'page' : undefined
                            "
                            @click="choose(item.id)"
                        >
                            {{ item.label }}
                        </button>
                    </div>
                </div>
            </div>
            <p v-if="!groups.length" role="status" class="no-results">
                没有匹配的菜单
            </p>
        </div>
    </nav>
</template>

<style scoped>
.admin-nav.sections {
    display: flex;
    flex-direction: column;
    flex-wrap: nowrap;
    gap: 0;
    min-height: 0;
    flex: 1;
}
.sections svg {
    width: 17px;
    height: 17px;
    fill: none;
    stroke: currentColor;
    stroke-width: 1.7;
    stroke-linecap: round;
    stroke-linejoin: round;
    flex-shrink: 0;
}
.menu-search {
    display: flex;
    align-items: center;
    border: 1px solid #447074;
    border-radius: 8px;
    background: #0b3037;
    color: #afd1d1;
    margin: 0 3px 10px;
    padding-left: 9px;
}
.menu-search:focus-within {
    outline: 2px solid #7dd5c7;
    outline-offset: 1px;
}
.menu-search input[type="search"] {
    min-width: 0;
    flex: 1;
    border: 0;
    color: #fff;
    padding: 0 8px;
    font-size: 14px;
    background: transparent;
    box-shadow: none;
    outline: 0;
    height: 36px;
    min-height: 36px;
}
.menu-search input::placeholder {
    color: #accdcc;
    opacity: 1;
}
.menu-search input::-webkit-search-cancel-button {
    display: none;
}
.sections .menu-search .clear {
    width: 34px;
    padding: 0;
    justify-content: center;
    min-height: 32px;
}
.menu-scroll {
    overflow-y: auto;
    overscroll-behavior: contain;
    scrollbar-width: thin;
    scrollbar-color: #4c767b transparent;
    min-height: 0;
    scroll-padding-block: 8px;
}
.area + .area {
    border-top: 1px solid #315b62;
    margin-top: 12px;
    padding-top: 8px;
}
.area-label,
.group-result,
.no-results {
    margin: 6px 10px;
    color: #a2c4c8;
    font-size: 12px;
    line-height: 1.6;
    font-weight: 600;
}
.group-result {
    margin: 13px 10px 4px;
}
.admin-nav .group-toggle {
    gap: 10px;
    min-height: 39px;
    padding: 8px 10px;
    font-size: 14px;
    color: #e5f2f2;
}
.group-toggle.selected {
    color: #9ceada;
}
.group-toggle .arrow {
    margin-left: auto;
    width: 14px;
    height: 14px;
    color: #9ec2c7;
}
.group-toggle[aria-expanded="true"] .arrow {
    transform: rotate(90deg);
}
.nav-children {
    margin: 2px 0 6px 18px;
    gap: 2px;
}
.nav-children .nav-item,
.sections .nav-item {
    white-space: normal;
    text-align: left;
}
.nav-children .nav-item {
    padding: 6px 10px;
    font-size: 13px;
    font-weight: 500;
}
.nav-children .nav-item[aria-current="page"] {
    font-weight: 700;
}
.sections button:focus-visible {
    outline: 2px solid #91e9dc;
    outline-offset: -3px;
}
@media (max-width: 760px) {
    .sections {
        --admin-control-height: 42px;
    }
    .menu-scroll {
        max-height: 55dvh;
    }
    .menu-search input[type="search"] {
        font-size: 16px;
    }
    .nav-children .nav-item {
        font-size: 14px;
    }
}
</style>
