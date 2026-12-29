import { ref, onMounted } from "vue";
import { request } from "../api/request";

export type TargetArchitecture = "x86_64" | "armv8";
export interface InventoryProfile {
    model: string;
    arch: string;
    buildArchitecture?: TargetArchitecture | null;
    firmware: string;
}
export interface TargetProfile {
    model: string;
    profiles: InventoryProfile[];
    legacyModel: string;
    legacyTarget: { unique: string; arch: string };
    firmware: string;
    architecture: TargetArchitecture | null;
}

export function readTargetProfile() {
    return request<TargetProfile>("/api/admin/platform/settings/target");
}

/** 仅用于新校验节点与供源预览。已经保存的节点保留原值。 */
export function useTargetProfile() {
    const profile = ref<TargetProfile>();
    onMounted(async () => {
        try {
            profile.value = (await readTargetProfile()) ?? undefined;
        } catch {
            profile.value = undefined;
        }
    });
    return profile;
}
