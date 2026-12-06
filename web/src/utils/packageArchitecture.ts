export function packageArchitectures(value: string) {
    return [...new Set(value.split(/[\s,]+/).filter(Boolean))];
}

export function architectureSummary(architectures: string[]) {
    if (architectures.length <= 2) return architectures.join("、") || "未声明";
    const main = architectures.includes("x86_64") ? "x86_64" : architectures[0];
    return `${main} 等 ${architectures.length} 个`;
}
