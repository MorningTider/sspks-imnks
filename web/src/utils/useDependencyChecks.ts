import { onUnmounted, ref } from "vue";
import {
    checkDependencySource,
    verifyDependencySource,
    type DependencyRoute,
} from "../api/dependencySources";
import { formatDateTime } from "./dateTime";
import { formatFileSize } from "./packageFile";

type Check = DependencyRoute & {
    message: string;
    failed?: boolean;
    sha256?: string | null;
};

export function useDependencyChecks() {
    const checks = ref<Check[]>([]);
    const checking = ref(false);
    const verifying = ref(false);
    let pending: AbortController | undefined;
    function clearChecks() {
        pending?.abort();
        pending = undefined;
        checking.value = false;
        checks.value = [];
    }
    onUnmounted(clearChecks);

    async function runChecks(
        catalog: string,
        ecosystem: string,
        routes: DependencyRoute[],
        file: boolean,
    ) {
        if (checking.value) return;
        const controller = new AbortController();
        pending = controller;
        checking.value = true;
        verifying.value = file;
        checks.value = routes.map((route) => ({
            ...route,
            message: file ? "正在下载并核验…" : "检测中…",
        }));
        await Promise.all(
            checks.value.map(async (row) => {
                try {
                    const probe = file
                        ? verifyDependencySource
                        : checkDependencySource;
                    const result = await probe(
                        catalog,
                        ecosystem,
                        row,
                        controller.signal,
                    );
                    if (controller.signal.aborted) return;
                    if (!result) throw new Error("未收到检测结果。");
                    const parts = [result.result];
                    if ("ok" in result) {
                        row.failed = !result.ok;
                        row.sha256 = result.sha256;
                        parts.push(result.sample);
                        if (result.bytes > 0)
                            parts.push(formatFileSize(result.bytes));
                    } else {
                        parts.push(result.target);
                        if (result.attempts > 1)
                            parts.push(result.attempts + " 次尝试");
                    }
                    if (result.status != null)
                        parts.push("HTTP " + result.status);
                    if (result.elapsedMillis != null)
                        parts.push(result.elapsedMillis + " ms");
                    if ("at" in result && result.at)
                        parts.push(formatDateTime(result.at));
                    row.message = parts.filter(Boolean).join(" · ");
                } catch (error) {
                    if (controller.signal.aborted) return;
                    row.failed = true;
                    row.message =
                        error instanceof Error ? error.message : "检测失败。";
                }
            }),
        );
        if (pending === controller) {
            pending = undefined;
            checking.value = false;
        }
    }
    return { checks, checking, verifying, clearChecks, runChecks };
}
