import { ref, onMounted } from "vue";
import { request } from "../api/request";

export function readTargetProfile() {
    return request<{ model: string; firmware: string }>(
        "/api/admin/platform/settings/target",
    );
}

/** 仅用于新校验节点与供源预览。已经保存的节点保留原值。 */
export function useTargetProfile() {
    const profile = ref<{ model: string; firmware: string }>();
    onMounted(async () => {
        try {
            profile.value = (await readTargetProfile()) ?? undefined;
        } catch {
            profile.value = undefined;
        }
    });
    return profile;
}
