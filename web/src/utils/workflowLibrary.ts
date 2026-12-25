import type {
    GitFile,
    LibraryDocument,
    LibraryFile,
    LibraryPlan,
    LibraryPreview,
    LibraryTemplate,
    WorkflowChange,
} from "../api/workflowLibrary";
import type { WorkflowConfiguration } from "../api/upstreamWorkflow";

const limit = 256 * 1024;
export async function readLibraryFile(file: File): Promise<LibraryFile> {
    if (!/\.(?:json|ya?ml)$/i.test(file.name))
        throw new Error("请选择 JSON 或 YAML 文件。");
    if (!file.size || file.size > limit)
        throw new Error("文件不能为空，最大 256 KiB。");
    let content: string;
    try {
        content = new TextDecoder("utf-8", { fatal: true }).decode(
            await file.arrayBuffer(),
        );
    } catch {
        throw new Error("无法读取文件，请确认使用 UTF-8 编码。");
    }
    if (!content.trim()) throw new Error("配置文件没有内容。");
    return { format: /\.json$/i.test(file.name) ? "JSON" : "YAML", content };
}

export function gitFileError(source: GitFile) {
    if (!source.sourceProjectId) return "请选择已配置仓库的来源项目。";
    if (!/^[a-f0-9]{40}$/.test(source.commit))
        return "请输入完整的 40 位小写提交 SHA。";
    const path = source.path;
    if (
        path.length > 240 ||
        !/\.(json|ya?ml)$/.test(path) ||
        path
            .split("/")
            .some(
                (part) =>
                    !/^[A-Za-z0-9_.-]+$/.test(part) ||
                    [".", "..", ".git"].includes(part.toLowerCase()),
            )
    )
        return "请填写仓库内的 JSON 或 YAML 相对路径，最多 240 个字符，目录和文件名仅可包含英文、数字、点、下划线与短横线。";
    return "";
}

export function templateGroups(items: LibraryTemplate[]) {
    const grouped = new Map<string, LibraryTemplate[]>();
    for (const item of items) {
        if (!grouped.has(item.name)) grouped.set(item.name, []);
        grouped.get(item.name)!.push(item);
    }
    return Array.from(grouped.values(), (versions) =>
        versions.sort((a, b) => b.version - a.version),
    );
}

// 比较模板的规范 JSON。只展示变化路径，限制单次渲染数量，不展示引用之外的参数原值。
export function templateChanges(previous: string, current: string) {
    const changes: WorkflowChange[] = [];
    let total = 0;
    function diff(a: unknown, b: unknown, path: string) {
        if (a === b) return;
        if (
            typeof a === "object" &&
            a !== null &&
            typeof b === "object" &&
            b !== null &&
            Array.isArray(a) === Array.isArray(b)
        ) {
            for (const key of new Set([...Object.keys(a), ...Object.keys(b)])) {
                diff(
                    Object.hasOwn(a, key)
                        ? (a as Record<string, unknown>)[key]
                        : undefined,
                    Object.hasOwn(b, key)
                        ? (b as Record<string, unknown>)[key]
                        : undefined,
                    path +
                        "/" +
                        key.replaceAll("~", "~0").replaceAll("/", "~1"),
                );
            }
            return;
        }
        total++;
        if (changes.length < 200)
            changes.push({
                path: path || "/",
                kind:
                    a === undefined
                        ? "ADD"
                        : b === undefined
                          ? "REMOVE"
                          : "CHANGE",
            });
    }
    diff(JSON.parse(previous), JSON.parse(current), "");
    return { changes, total };
}

export function importPlan(
    projectId: string,
    doc: LibraryDocument,
    bindings: Record<string, string>,
    template?: LibraryTemplate,
): LibraryPlan {
    return {
        projectId,
        format: doc.format,
        content: doc.content,
        bindings: Object.fromEntries(
            doc.slots
                .filter(
                    (slot) =>
                        Object.hasOwn(bindings, slot.key) &&
                        bindings[slot.key].trim() !== "",
                )
                .map(({ key }) => [key, bindings[key]]),
        ),
        ...(template ? { templateId: template.id } : {}),
    };
}
export function canSaveDraft(preview?: LibraryPreview) {
    return (
        !!preview?.valid && !preview.missing.length && !preview.issues.length
    );
}

export function safeDraft(
    current: WorkflowConfiguration,
    draft: WorkflowConfiguration,
) {
    if ((draft.revision ?? "") !== (current.revision ?? ""))
        throw new Error("目标流水线已更改，请重新预览后创建草稿。");
    if (
        draft.scheduled ||
        draft.entries?.some((entry) => entry.enabled && entry.mode !== "MANUAL")
    )
        throw new Error("草稿含有自动触发入口，请重新预览并保存草稿。");
    return draft;
}

export function saveDocument(documentFile: LibraryFile, name: string) {
    const json = documentFile.format === "JSON";
    const blob = new Blob([documentFile.content], {
        type: json ? "application/json" : "application/yaml",
    });
    const link = document.createElement("a");
    link.href = URL.createObjectURL(blob);
    link.download =
        (name.replace(/[^a-z0-9\u4e00-\u9fff_-]/gi, "_").slice(0, 96) ||
            "workflow") + (json ? ".json" : ".yaml");
    link.click();
    window.setTimeout(() => URL.revokeObjectURL(link.href), 1000);
}
