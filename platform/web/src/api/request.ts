interface Result<T> {
    data: T;
    msg: string;
}

interface CsrfToken {
    headerName: string;
    token: string;
}

export async function request<T>(
    path: string,
    options: RequestInit = {},
): Promise<T | null> {
    const headers = new Headers(options.headers);
    if (options.method && options.method !== "GET") {
        const csrf = await request<CsrfToken>("/api/public/csrf");
        if (!csrf) throw new Error("无法获取请求验证令牌");
        headers.set(csrf.headerName, csrf.token);
    }

    const response = await fetch(path, { ...options, headers });
    if (!response.ok) {
        const body = await response.json().catch(() => null);
        throw new Error(
            body?.msg || body?.message || "请求失败：" + response.status,
        );
    }
    if (
        response.status === 204 ||
        response.headers.get("content-length") === "0"
    ) {
        return null;
    }
    const result: Result<T> = await response.json();
    return result.data;
}
