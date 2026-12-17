export interface ContainerInsight {
    file: string;
    digest: string;
    service: string;
    image: string;
    context: string;
    dockerfile: string;
    target: string;
    executable: string;
    ports: string[];
    variables: string[];
    volumes: string[];
    dependencies: string[];
    checks: string[];
}
export const layerCache = "# sspks-cache=project\n";
export function withCache(command: string, enabled: boolean) {
    const body = command.startsWith(layerCache)
        ? command.slice(layerCache.length)
        : command;
    return enabled ? layerCache + body : body;
}

export function containerCandidates(
    items: ContainerInsight[],
    allowed: boolean,
) {
    const result = [];
    const files = new Map<string, ContainerInsight[]>();
    for (const item of items) {
        if (
            !/^[A-Za-z0-9_.@+ /-]+$/.test(item.file) ||
            item.file.startsWith("/") ||
            item.file.split("/").includes("..") ||
            !/^[a-f0-9]{64}$/.test(item.digest)
        )
            continue;
        const group = files.get(item.file) ?? [];
        group.push(item);
        files.set(item.file, group);
    }
    for (const [file, group] of files) {
        const first = group[0];
        const name = file.split("/").pop()!;
        const workDirectory =
            file.slice(0, file.lastIndexOf("/") + 1).replace(/\/$/, "") || ".";
        const isCompose = !!first.service;
        const ports = [
            ...new Set(
                group.flatMap((item) =>
                    item.ports
                        .filter(
                            (value) =>
                                /^\d+(?::\d+)?$/.test(value) &&
                                (!isCompose || value.includes(":")),
                        )
                        .map((value) => value.split(":")[0]),
                ),
            ),
        ];
        const port = ports.length === 1 ? ports[0] : "";
        if (!isCompose && /^(?:Dockerfile|Containerfile)$/.test(name)) {
            const target = /^[A-Za-z0-9_][A-Za-z0-9_-]*$/.test(first.target)
                ? " --target " + first.target
                : "";
            const ready = !!target || first.image.toLowerCase() === "scratch";
            const build =
                "docker buildx build --platform linux/amd64 --file " +
                name +
                target;
            result.push({
                template: name + " · 原生导出",
                workDirectory,
                executor: "buildkit-shell" as const,
                command:
                    layerCache +
                    (ready
                        ? build + " --output type=local,dest=dist ."
                        : 'export_path=""\n: "${export_path:?请填写镜像内的应用目录，如 /opt/app}"\n' +
                          build +
                          ' --output type=local,dest=/output/rootfs .\nmkdir dist\ncp -R "/output/rootfs/$export_path/." dist/'),
                artifactPath: "dist",
                port,
                compose: false,
                hint: ready
                    ? "导出 " +
                      (first.target || "最终 scratch 阶段") +
                      "，核对原生启动命令和运行库。"
                    : "需先填写 export_path，仅提取应用目录。请核对运行库和 DSM 入口。",
            });
        }
        if (!allowed) continue;
        if (
            isCompose &&
            (!/^(?:docker-)?compose\.ya?ml$/.test(name) ||
                group.some((item) => item.checks.length))
        )
            continue;
        if (
            !isCompose &&
            (!/^(?:Dockerfile|Containerfile)$/.test(name) ||
                first.image === "scratch")
        )
            continue;
        const count = isCompose
            ? group.filter((item) => item.context).length
            : 1;
        const command =
            "python3 -I /sspks-compose.py " +
            name +
            " " +
            first.digest +
            (!isCompose && port ? " " + port + ":" + port : "");
        result.push({
            template: name + " · 容器运行",
            workDirectory,
            executor: count ? ("buildkit-shell" as const) : ("shell" as const),
            command: (count ? layerCache : "") + command,
            compose: true,
            artifactPath: "sspks-bundle",
            port,
            hint:
                "创建准备和组包两个步骤。预载 " +
                count +
                " 个镜像，安装端另需获取 " +
                (group.length - count) +
                " 个外部镜像。构建环境需提供 Bash、Python 3 和 Docker Compose v2。" +
                (!isCompose
                    ? port
                        ? "将映射 " +
                          port +
                          ":" +
                          port +
                          "，可编辑映射或删除最后一个参数。"
                        : "默认不发布端口，可追加 主机端口:容器端口。"
                    : ""),
        });
    }
    return result.sort((a, b) => Number(a.compose) - Number(b.compose));
}

export function suggestInfo(
    info: string,
    repository: string,
    version: string,
    firmware: string,
    port: string,
    compose: boolean,
) {
    const name =
        repository
            .split("/")
            .pop()
            ?.replace(/\.git$/, "") ?? "";
    const fields: Record<string, string> = {};
    if (!info.trim() && /^[A-Za-z0-9_.-]{1,110}$/.test(name)) {
        fields.package =
            name.toLowerCase() + (compose ? "-compose" : "-native");
        fields.displayname = name;
        fields.description = name;
        fields.arch = "x86_64";
        if (/^\d+\.\d+(?:\.\d+)?-\d+$/.test(firmware))
            fields.os_min_ver = firmware;
        const release = version.replace(/^(?:v|release-)/, "");
        if (/^\d+(?:[._-]\d+)+$/.test(release)) fields.version = release;
    }
    if (compose) {
        const pattern =
            /^[ \t]*install_dep_packages[ \t]*=[ \t]*(["'])([^"'\n]*)\1[ \t]*$/m;
        const match = pattern.exec(info);
        if (!match && !/^[ \t]*install_dep_packages\s*=/m.test(info))
            fields.install_dep_packages = "ContainerManager>=1432";
        else if (match && !/(^|:)ContainerManager\b/.test(match[2]))
            info = info.replace(
                pattern,
                () =>
                    'install_dep_packages="' +
                    [match[2], "ContainerManager>=1432"]
                        .filter(Boolean)
                        .join(":") +
                    '"',
            );
    }
    if (
        port &&
        !/^[ \t]*adminport\s*=/m.test(info) &&
        /^\d{1,5}$/.test(port) &&
        Number(port) > 0 &&
        Number(port) <= 65535
    ) {
        fields.adminport = port;
    }
    const extra = Object.entries(fields).map(
        ([key, value]) => key + '="' + value + '"',
    );
    return extra.length
        ? [info.trimEnd(), ...extra].filter(Boolean).join("\n") + "\n"
        : info;
}

export function composeService(port: string) {
    if (!/^\d{1,5}$/.test(port) || Number(port) < 1 || Number(port) > 65535)
        return "";
    return [
        "#!/bin/sh",
        "# Container Manager 管理启停。请按应用协议核对本机 HTTP 探测。",
        'case "$1" in',
        "  start|stop) exit 0 ;;",
        "  status) curl -s --connect-timeout 2 --max-time 5 -o /dev/null http://127.0.0.1:" +
            port +
            "/ || exit 1 ;;",
        "  *) exit 1 ;;",
        "esac",
        "",
    ].join("\n");
}
