export const terminalInputLimit = 65536;

export type TerminalPaste =
    { error: string } | { text: string; confirm: boolean; trimmed: boolean };

export function planTerminalPaste(raw: string): TerminalPaste {
    if (raw.length > terminalInputLimit)
        return { error: "粘贴内容过长，请分段粘贴。" };
    // ESC 和其他控制字符可能改变远端的输入模式，或触发无法在预览中看出的按键。
    if (
        /[\x00-\x08\x0b\x0c\x0e-\x1f\x7f-\x9f\u202a-\u202e\u2066-\u2069]/.test(
            raw,
        )
    )
        return { error: "含有不可见的控制字符，已取消粘贴。" };
    const lines = raw.replace(/\r\n?/g, "\n").split("\n");
    const confirm = lines.length > 1 || raw.includes("\t");
    const trimmed = lines.at(-1) === "";
    while (lines.at(-1) === "") lines.pop();
    if (!lines.length) return { error: "没有可以粘贴的文字。" };
    return { text: lines.join("\n"), confirm, trimmed };
}
