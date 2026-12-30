import type { NetworkCatalog } from "../api/networkCatalog";

const identifier = /^[a-zA-Z0-9_-]{1,64}$/;
const label = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/;
function domain(value: string) {
    const parts = value.split(".");
    return (
        value.length <= 253 &&
        parts.length > 1 &&
        parts.every((part) => label.test(part)) &&
        /^[a-z]/.test(parts.at(-1)!) &&
        !/\.(?:local|localhost)$/.test(value)
    );
}

function unique(values: string[]) {
    return new Set(values).size === values.length;
}

function validateIds(kind: string, items: { id: string }[]) {
    const ids = items.map((item) => item.id);
    if (!ids.every((id) => identifier.test(id)))
        throw new Error(
            kind + "标识限 1 至 64 个英文字母、数字、下划线或短横线。",
        );
    if (!unique(ids)) throw new Error(kind + "标识不能重复。");
}

// 提交完整修订。将可选的空白字段还原为 null，保留冲突时编辑中的原始内容。
export function catalogPayload(draft: NetworkCatalog): NetworkCatalog {
    const registries = draft.registries
        .map((host) => host.trim())
        .filter(Boolean);
    if (!registries.length) throw new Error("至少保留一个预热仓库。");
    if (!unique(registries)) throw new Error("预热仓库不能重复。");
    for (const host of registries) {
        const match = /^([a-z0-9.-]+)(?::([1-9]\d{0,4}))?$/.exec(host);
        if (!match || !domain(match[1]) || Number(match[2] ?? 0) > 65535)
            throw new Error(
                "预热仓库只填写主机名，可附端口，不含协议、账号或路径。",
            );
    }
    const mirrors = draft.mirrors.map((item) => ({
        id: item.id.trim(),
        host: item.host.trim(),
        authHost: item.authHost?.trim() || null,
        cdnHost: item.cdnHost?.trim() || null,
        fallbacks: item.fallbacks,
    }));
    validateIds("镜像站", mirrors);
    if (!unique(mirrors.map((item) => item.host)))
        throw new Error("镜像站主机域名不能重复。");
    for (const mirror of mirrors) {
        if (
            ![mirror.host, mirror.authHost, mirror.cdnHost].every(
                (host) => host === null || domain(host),
            )
        )
            throw new Error(
                "镜像站、匿名认证和 CDN 只填写小写域名，不含协议、端口或路径。",
            );
        if (mirror.fallbacks.length > 8 || !unique(mirror.fallbacks))
            throw new Error(mirror.id + " 最多可选 8 个备用站，不能重复。");
        if (
            mirror.fallbacks.some(
                (id) =>
                    !mirrors.some(
                        (other) =>
                            other.id === id && other.host !== mirror.host,
                    ),
            )
        )
            throw new Error(
                "请为 " +
                    mirror.id +
                    " 选择域名不同且已登记的备用站，或取消备用站。",
            );
    }
    const proxies = draft.proxies.map((item) => ({
        id: item.id.trim(),
        url: item.url.trim(),
    }));
    validateIds("代理", proxies);
    for (const proxy of proxies) {
        const match =
            /^http:\/\/(?:[a-z0-9.-]+|\[[\da-f:.]+\]):([1-9]\d{0,4})$/.exec(
                proxy.url,
            );
        if (!match || Number(match[1]) > 65535)
            throw new Error(
                "代理地址应为 http://主机:端口，不得包含账号、密码或路径。",
            );
    }
    return {
        revision: draft.revision,
        managed: draft.managed,
        registries,
        mirrors,
        proxies,
    };
}
