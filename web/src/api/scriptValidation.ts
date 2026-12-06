import { request } from "./request";

export type ScriptRuntime = "shell" | "python" | "npm" | "pnpm";

export interface ScriptDiagnosis {
    valid: boolean;
    line: number | null;
    column: number | null;
    message: string;
}

export function checkScript(runtime: ScriptRuntime, code: string) {
    return request<ScriptDiagnosis>("/api/admin/build/script-validation", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ runtime, code }),
    });
}
