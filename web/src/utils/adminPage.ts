import { computed, ref, shallowRef } from "vue";
import { request } from "../api/request";

export interface ListPage<T> {
    items: T[];
    total: number;
    page: number;
    pageSize: number;
}

export function requestPage<T, Extra = unknown>(
    path: string,
    page: number,
    filters: Record<string, string> = {},
) {
    const query = new URLSearchParams({ page: String(page), ...filters });
    return request<ListPage<T> & Extra>(path + "?" + query);
}

export function useAdminPage<Page extends ListPage<unknown>>(
    fetchPage: (
        page: number,
        filters: Record<string, string>,
    ) => Promise<Page | null>,
    readFilters: () => Record<string, string> = () => ({}),
) {
    const data = shallowRef<Page | null>(null);
    const busy = ref(false);
    const error = ref("");
    const page = computed(() => data.value?.page ?? 1);
    const pageSize = computed(() => data.value?.pageSize ?? 20);
    const total = computed(() => data.value?.total ?? 0);
    const pageCount = computed(() =>
        Math.max(1, Math.ceil(total.value / pageSize.value)),
    );
    let requestId = 0;
    let filters = readFilters();

    async function load(nextPage = page.value) {
        const id = ++requestId;
        busy.value = true;
        error.value = "";
        try {
            const result = await fetchPage(nextPage, filters);
            if (id === requestId) data.value = result;
        } catch (failure) {
            if (id !== requestId) return;
            data.value = null;
            error.value =
                failure instanceof Error ? failure.message : "无法读取列表。";
        } finally {
            if (id === requestId) busy.value = false;
        }
    }

    function search() {
        filters = readFilters();
        return load(1);
    }

    return {
        data,
        page,
        pageSize,
        pageCount,
        total,
        busy,
        error,
        load,
        search,
    };
}
