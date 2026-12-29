import type {
    AcceptancePolicy,
    TemplateContent,
} from "../types/autoAcceptance";
import { parsePolicy, policyProblem } from "./autoAcceptance";

export function templateContent(name: string, text: string): TemplateContent {
    if (!name.trim() || name.trim().length > 100)
        throw new Error("模板名称请填写 1 至 100 个字符。");
    const policy = parsePolicy(text);
    if (policy.ai || policy.aiProvider !== undefined)
        throw new Error("模型服务只能在项目中选择，请移除模板中的模型设置。");
    const problem = policyProblem(policy, []);
    if (problem) throw new Error(problem);
    return { name: name.trim(), policy };
}

export function sharedPolicy(policy: AcceptancePolicy) {
    const { ai, aiProvider, ...shared } = policy;
    return shared;
}

export function exportBundle(template: TemplateContent) {
    return JSON.stringify(
        {
            schemaVersion: 1,
            name: template.name,
            policy: sharedPolicy(template.policy),
        },
        null,
        2,
    );
}

export function parseBundle(text: string): TemplateContent {
    if (new TextEncoder().encode(text).length > 262144)
        throw new Error("模板文件不能超过 256 KiB。");
    let value;
    try {
        value = JSON.parse(text);
    } catch {
        throw new Error("无法读取模板 JSON 文件。");
    }
    if (
        value?.schemaVersion !== 1 ||
        typeof value.name !== "string" ||
        Object.keys(value).some(
            (key) => !["schemaVersion", "name", "policy"].includes(key),
        )
    )
        throw new Error("请导入版本 1 的验收模板，仅包含名称和策略。");
    return templateContent(value.name, JSON.stringify(value.policy));
}
