import {
    computed,
    onActivated,
    onBeforeUnmount,
    onDeactivated,
    onMounted,
    ref,
    watch,
    type Ref,
} from "vue";

export const refreshOptions = [0, 2, 3, 4, 5, 8, 10, 15, 30, 60, 300];
const settings = new Map<string, Ref<number>>();

/** 同一看板的多个视图共用选择。只保存本浏览器的显示偏好。 */
export function useRefreshInterval(scope: string, initial = 15) {
    const current = settings.get(scope);
    if (current) return current;
    const key = "sspks.refresh." + scope;
    const seconds = ref(initial);
    if (typeof window === "undefined") return seconds;
    try {
        const saved = window.localStorage.getItem(key);
        if (refreshOptions.some((option) => String(option) === saved))
            seconds.value = Number(saved);
    } catch {
        // 禁止持久化时仍可在本次会话内切换。
    }
    const preference = computed({
        get: () => seconds.value,
        set(value: number) {
            if (!refreshOptions.includes(value)) return;
            seconds.value = value;
            try {
                window.localStorage.setItem(key, String(value));
            } catch {
                // 存储不可用不影响本次选择。
            }
        },
    });
    settings.set(scope, preference);
    return preference;
}

/** 首次加载由使用方负责。请求结束后再计时，切回前台补一次，不重放错过的轮次。 */
export function usePolling(
    seconds: Readonly<Ref<number>>,
    refresh: () => unknown,
) {
    let timer: number | undefined;
    let active = false;
    let running = false;
    function clear() {
        window.clearTimeout(timer);
        timer = undefined;
    }
    function enabled() {
        return active && !document.hidden && seconds.value > 0 && !running;
    }
    function schedule() {
        clear();
        if (enabled()) timer = window.setTimeout(tick, seconds.value * 1000);
    }
    async function tick() {
        clear();
        if (!enabled()) return;
        running = true;
        try {
            await refresh();
        } finally {
            running = false;
            if (active) schedule();
        }
    }
    function visibilityChanged() {
        if (document.hidden) clear();
        else void tick();
    }
    function pause() {
        active = false;
        clear();
        document.removeEventListener("visibilitychange", visibilityChanged);
    }
    function start() {
        if (active) return;
        active = true;
        document.addEventListener("visibilitychange", visibilityChanged);
        schedule();
    }
    watch(seconds, schedule);
    onMounted(start);
    onActivated(start);
    onDeactivated(pause);
    onBeforeUnmount(pause);
}
