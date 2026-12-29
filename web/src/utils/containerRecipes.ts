import composePolicy from "../../../server/src/main/resources/compose-policy.json" with { type: "json" };

export const composeDependency =
    composePolicy.packageId + ">=" + composePolicy.minimumBuild;

export interface ContainerInsight {
    file: string;
    digest: string;
    compatibleDigest?: string;
    adaptationDigest?: string;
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
    buildArguments?: string[];
    dataMounts?: string[];
    nativeLaunch?: {
        directory: string;
        program: string;
        runtime?: "elf" | "python" | "node" | "java";
        arguments: string[];
        environment: string[];
    } | null;
}
export const layerCache = "# sspks-cache=project\n";
export function withCache(command: string, enabled: boolean) {
    const body = command.startsWith(layerCache)
        ? command.slice(layerCache.length)
        : command;
    return enabled ? layerCache + body : body;
}

export function isNativeExport(step?: {
    executor: string;
    artifactPath: string;
    command?: string | null;
}) {
    return (
        step?.executor === "buildkit-shell" &&
        step.artifactPath === "sspks-native" &&
        Boolean(step.command?.includes("/sspks-native.py "))
    );
}

// Never interpolate arbitrary upstream text into either shell script.
function nativeCandidate(
    item: ContainerInsight,
    port: string,
    executable: string,
) {
    const plan = item.nativeLaunch;
    const safe = (value: string) =>
        value.length <= 180 &&
        /^[a-zA-Z0-9_][a-zA-Z0-9_.-]*(?:\/[a-zA-Z0-9_][a-zA-Z0-9_.-]*)*$/.test(
            value,
        );
    if (
        !plan ||
        (plan.directory !== "." && !safe(plan.directory)) ||
        !safe(plan.program)
    )
        return;
    const runtime = plan.runtime;
    let binary = "./" + plan.program;
    let dependency = "";
    if (runtime === "elf") binary = "./sspks-run";
    else if (runtime) {
        if (!["python", "node", "java"].includes(runtime)) return;
        const path =
            /^\/var\/packages\/([a-zA-Z0-9_][a-zA-Z0-9_.-]{0,127})\/target\/(.+)$/.exec(
                executable,
            );
        if (
            path &&
            safe(path[2]) &&
            (runtime === "python"
                ? /(^|\/)python(?:3(?:\.[0-9]+)?)?$/.test(path[2])
                : path[2].split("/").pop() === runtime)
        ) {
            dependency = path[1];
            binary =
                executable + (runtime === "java" ? " -jar " : " ") + binary;
        } else binary = executable ? "" : "./sspks-run";
    }
    const args: string[] = [];
    for (const arg of plan.arguments) {
        if (/^--data(?:-dir)?[= ]@data$/.test(arg))
            args.push(arg.replace("@data", '"$SPK_DATA_DIR"'));
        else if (
            /^(?:serve|server|--foreground|--no-daemon|--host[= ](?:127\.0\.0\.1|0\.0\.0\.0)|--port[= ][0-9]{1,5})$/.test(
                arg,
            )
        )
            args.push(arg);
        else return;
    }
    const env: string[] = [];
    for (const key of plan.environment) {
        if (key === "PORT" && port) env.push("PORT=" + port);
        else if (key === "DATA_DIR") env.push('DATA_DIR="$SPK_DATA_DIR"');
        else if (runtime === "node" && key === "NODE_ENV=production")
            env.push(key);
        else if (
            runtime === "python" &&
            ["PYTHONDONTWRITEBYTECODE=1", "PYTHONUNBUFFERED=1"].includes(key)
        )
            env.push(key);
        else return;
    }
    return {
        dependency,
        runtime,
        launch:
            binary &&
            [...(env.length ? ["env", ...env] : []), binary, ...args].join(" "),
        paths:
            plan.directory +
            " " +
            plan.program +
            (runtime ? " --runtime " + runtime : "") +
            (runtime && runtime !== "elf" && !executable
                ? " --bundle-runtime"
                : ""),
    };
}

export interface RecipeInputs {
    executable?: string;
    parameters?: string[];
    files?: string[];
}

export function parseInputs(
    executable: string,
    parameters: string,
    files: string,
): RecipeInputs {
    const lines = (raw: string) => raw.trim().split(/\s+/).filter(Boolean);
    const pairs = lines(parameters);
    if (
        pairs.length > 32 ||
        pairs.some(
            (value) =>
                !/^[a-zA-Z_][a-zA-Z0-9_]{0,63}=[a-zA-Z0-9_.\/:+-]{0,128}$/.test(
                    value,
                ) ||
                /pass|token|secret|key|credential|auth|proxy|buildkit|ssh|cookie/i.test(
                    value.split("=")[0],
                ),
        )
    )
        throw new Error("只允许公开的 NAME=value 参数，不能填入密码或令牌。");
    const mounts = lines(files);
    const valid = (path: string) =>
        /^\.\/[A-Za-z0-9_][A-Za-z0-9_.-]*(?:\/[A-Za-z0-9_][A-Za-z0-9_.-]*)*$/.test(
            path,
        ) && path.split("/")[1] !== "sspks-data";
    const targets = new Set<string>();
    for (const path of mounts) {
        const writable = path.startsWith("rw:");
        const names = (writable ? path.slice(3) : path).split("=");
        if (
            mounts.length > 16 ||
            names.length > (writable ? 2 : 1) ||
            !names.every(valid) ||
            targets.has(names[0])
        )
            throw new Error(
                "每个挂载只填一次。支持 ./config、rw:./data 或 rw:./new=./old，最多 16 个。",
            );
        targets.add(names[0]);
    }
    return { executable: executable.trim(), parameters: pairs, files: mounts };
}

export function withRuntimeDependency(info: string, dependency?: string) {
    if (!dependency) return info;
    if (!/^[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,127}$/.test(dependency))
        throw new Error("运行时套件标识无效。");
    if (!/^\s*install_dep_packages\s*=/m.test(info))
        return info.trimEnd() + '\ninstall_dep_packages="' + dependency + '"\n';
    return info.replace(
        /^([ \t]*install_dep_packages[ \t]*=[ \t]*)(["'])([^"'\n]*)\2/m,
        (line, prefix, quote, items: string) =>
            items.split(":").some((x) => x.split(/[<>=]/)[0] === dependency)
                ? line
                : prefix +
                  quote +
                  [items, dependency].filter(Boolean).join(":") +
                  quote,
    );
}

export function containerCandidates(
    items: ContainerInsight[],
    allowed: boolean,
    options: RecipeInputs = {},
) {
    const inputsChecked = parseInputs(
        options.executable ?? "",
        (options.parameters ?? []).join(" "),
        (options.files ?? []).join(" "),
    );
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
        const compatibility = /^[a-f0-9]{64}$/.test(
            first.compatibleDigest ?? "",
        )
            ? " --compatible " + first.compatibleDigest
            : "";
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
            const native = nativeCandidate(
                first,
                port,
                inputsChecked.executable ?? "",
            );
            if (native) {
                result.push({
                    template: name + " · 原生服务",
                    workDirectory,
                    executor: "buildkit-shell" as const,
                    command:
                        layerCache +
                        "python3 -I /sspks-native.py " +
                        name +
                        " " +
                        first.digest +
                        " " +
                        native.paths +
                        compatibility,
                    dependency: native.dependency,
                    runtime: native.runtime,
                    incomplete: !native.launch,
                    artifactPath: "sspks-native",
                    launch: native.launch,
                    port,
                    compose: false,
                    hint: !native.launch
                        ? "请配置 DSM 的 " +
                          native.runtime +
                          " 可执行文件路径后重新分析。"
                        : (native.dependency
                              ? "依赖 DSM 套件 " + native.dependency
                              : native.runtime && native.runtime !== "elf"
                                ? "从最终镜像自动提取 " +
                                  native.runtime +
                                  " 运行时及动态库"
                                : "校验 x86_64 程序，提取动态加载器和链接库") +
                          "。启动命令 " +
                          native.launch,
                });
            }
            const target = /^[A-Za-z0-9_][A-Za-z0-9_-]*$/.test(first.target)
                ? " --target " + first.target
                : "";
            const ready = !!target || first.image.toLowerCase() === "scratch";
            const build =
                'docker buildx build --platform "$SPK_WORKER_TARGET_PLATFORM" --file ' +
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
                incomplete: !ready,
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
        const convert = group.some((item) => item.dataMounts?.length);
        const inputs =
            command +
            compatibility +
            (convert ? " --map-data" : "") +
            (isCompose
                ? inputsChecked.parameters!.map((p) => " --set " + p).join("") +
                  inputsChecked
                      .files!.map((p) =>
                          p.startsWith("rw:")
                              ? " --persist-data " + p.slice(3)
                              : " --include-data " + p,
                      )
                      .join("")
                : "");
        const external = group.filter((item) => !item.context);
        if (
            isCompose &&
            external.length &&
            external.every((item) => /@sha256:[a-f0-9]{64}$/.test(item.image))
        ) {
            result.push({
                template: name + " · 全部镜像随包分发",
                workDirectory,
                executor: "buildkit-shell" as const,
                command: layerCache + inputs + " --preload",
                compose: true,
                optional: true,
                convert,
                artifactPath: "sspks-bundle",
                port,
                hint: "由隔离 BuildKit 获取固定摘要的外部镜像，随本地镜像一起预载。需要构建端可访问镜像源并有再分发许可。",
            });
        }
        result.push({
            template: name + " · 容器运行",
            workDirectory,
            executor: count ? ("buildkit-shell" as const) : ("shell" as const),
            command: (count ? layerCache : "") + inputs,
            convert,
            manifest: isCompose,
            manifestPath: isCompose ? file : undefined,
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

// 保留上游的应用版本，将标签中的修订号转成 INFO 使用的数字后缀。
export function revisionTagVersion(tag: string) {
    const match = tag.match(/(\d+(?:\.\d+)+)-r(\d{1,9})$/);
    if (!match || Number(match[2]) === 0) return "";
    return match[1] + "-" + Number(match[2]);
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
        const release =
            revisionTagVersion(version) ||
            version.replace(/^(?:v|release-)/, "");
        if (/^\d+(?:[._-]\d+)+$/.test(release)) fields.version = release;
    }
    if (compose) {
        const pattern =
            /^[ \t]*install_dep_packages[ \t]*=[ \t]*(["'])([^"'\n]*)\1[ \t]*$/m;
        const match = pattern.exec(info);
        if (!match && !/^[ \t]*install_dep_packages\s*=/m.test(info))
            fields.install_dep_packages = composeDependency;
        else if (
            match &&
            !match[2]
                .split(":")
                .some(
                    (entry) =>
                        entry.split(/[=<>]/, 1)[0].trim() ===
                        composePolicy.packageId,
                )
        )
            info = info.replace(
                pattern,
                () =>
                    'install_dep_packages="' +
                    [match[2], composeDependency].filter(Boolean).join(":") +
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
