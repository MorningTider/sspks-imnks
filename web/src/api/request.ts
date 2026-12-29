interface Result<T> {
    data: T;
    msg: string;
}

interface CsrfToken {
    headerName: string;
    token: string;
}

class RequestFailure extends Error {
    readonly status: number;
    readonly errorCode?: string;
    constructor(message: string, status: number, errorCode?: string) {
        super(message);
        this.status = status;
        this.errorCode = errorCode;
    }
}
export function requestErrorCode(error: unknown) {
    return error instanceof RequestFailure ? error.errorCode : undefined;
}

export function revisionConflict(error: unknown) {
    return error instanceof RequestFailure && error.status === 409;
}

export function authorizationDenied(error: unknown) {
    return (
        error instanceof RequestFailure &&
        (error.status === 401 || error.status === 403)
    );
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
        throw new RequestFailure(
            body?.msg || body?.message || "请求失败：" + response.status,
            response.status,
            typeof body?.errorCode === "string" ? body.errorCode : undefined,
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
