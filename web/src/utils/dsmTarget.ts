export function validArchitecture(value: unknown): value is string {
    return (
        typeof value === "string" &&
        /^(?!mips|noarch$)[a-z0-9][a-z0-9_]{0,39}$/.test(value)
    );
}

// DSM 返回的是完整 unique 标识，型号中的 + 属于标识的一部分。
export function modelArchitecture(value: string) {
    const match =
        /^synology_(x86_64|[a-z0-9]+)_([a-z0-9][a-z0-9+_.-]{0,63})$/i.exec(
            value.trim(),
        );
    const chip = match?.[1].toLowerCase();
    return validArchitecture(chip) ? chip : null;
}
