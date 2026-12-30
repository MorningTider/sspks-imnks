import { request } from "./request";

export interface LanguageRule {
    template: string;
    enabled: boolean;
    markers: string[][];
    constraint: string;
    preset: string;
}
export interface LanguageDirectory {
    revision: number;
    rules: LanguageRule[];
    presets: string[];
    defaults: Record<
        string,
        {
            markers: string[][];
            primary: string;
            repository: string;
            executor: string;
            tools: string[];
            required?: string[];
        }
    >;
}
const path = "/api/admin/toolchains/languages";
export function readLanguages() {
    return request<LanguageDirectory>(path);
}
export function saveLanguages(revision: number, rules: LanguageRule[]) {
    return request<LanguageDirectory>(path, {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ revision, rules }),
    });
}
