import { onMounted, onBeforeUnmount } from "vue";
import type {
    AccessDevice,
    SpaceDevice,
    ProjectDraft,
    SpaceProject,
} from "../api/memberSpace";
import type { TerminalTarget } from "../api/deviceTerminal";

export const roleNames = {
    ADMIN: "管理员",
    DEVELOPER: "开发者",
    REVIEWER: "审核人",
    VIEWER: "只读成员",
};
/** 服务端逐次检查权限，页面回到前台或保持可见时同步已撤销的授权。 */
export function watchAccess(refresh: () => Promise<void>) {
    let timer: number;
    let updating = false;
    async function recheck() {
        if (updating || document.hidden) return;
        updating = true;
        try {
            await refresh();
        } finally {
            updating = false;
        }
    }
    onMounted(() => {
        document.addEventListener("visibilitychange", recheck);
        timer = window.setInterval(recheck, 60_000);
    });
    onBeforeUnmount(() => {
        document.removeEventListener("visibilitychange", recheck);
        window.clearInterval(timer);
    });
}
export const draftStates = {
    PENDING: "待审核",
    APPROVED: "已通过",
    REJECTED: "已驳回",
};
export function terminalEligible(device?: AccessDevice) {
    return device?.environment === "TEST" && device.terminalEligible;
}
export function terminalTargets(devices: SpaceDevice[]): TerminalTarget[] {
    return devices.flatMap((d) => {
        if (
            !d.terminal ||
            d.environment !== "TEST" ||
            !d.fingerprint ||
            !d.username ||
            !d.host ||
            !d.port
        )
            return [];
        return [
            {
                id: d.deviceId,
                name: d.name,
                environment: d.environment,
                host: d.host,
                username: d.username,
                port: d.port,
                fingerprint: d.fingerprint,
            },
        ];
    });
}

export function draftActions(
    project: SpaceProject,
    draft: ProjectDraft,
    username: string,
) {
    const same = project.projectId === draft.projectId;
    const current = same && draft.revision === project.revision;
    const admin = project.role === "ADMIN";
    const reviewer = project.role === "REVIEWER" || admin;
    const own = draft.creator === username;
    return {
        current,
        read: same && (reviewer || (project.role === "DEVELOPER" && own)),
        review: current && reviewer && !own && draft.status === "PENDING",
        import: current && admin && draft.status === "APPROVED",
    };
}
