import type { UpgradePolicy } from "../api/buildTasks";

function managedDirectory(value: string) {
    const directory = value.trim() || "data";
    if (
        directory.length > 240 ||
        !/^[A-Za-z0-9_][A-Za-z0-9_.-]*(?:\/[A-Za-z0-9_][A-Za-z0-9_.-]*)*$/.test(
            directory,
        )
    ) {
        throw new Error(
            "持久化子目录须使用不超过 240 个字符的相对路径，例如 data 或 app/config。",
        );
    }
    return directory;
}

/** 只保护平台实际创建的目录。未声明就绪协议时保留快照，不用进程存活推断可以清理。 */
export function nativeUpgradePolicy(dataDirectory: string): UpgradePolicy {
    const directory = managedDirectory(dataDirectory);
    return {
        paths: [directory],
        rules: {
            lifecycle: {
                persistentPaths: [directory],
                verifyStop: true,
                verifyStart: true,
                allowRestore: true,
            },
        },
    };
}

function shellLiteral(value: string): string {
    return "'" + value.replaceAll("'", "'\\''") + "'";
}

function foregroundCommand(command: string): string {
    const executable = command.trim().replace(/^(?:exec(?:[ \t]+|$))+/, "");
    if (!executable) throw new Error("exec 后需要填写可执行命令。");
    return shellLiteral("exec " + executable);
}

export function nativeServiceScript(
    command: string,
    dataDirectory: string,
    readinessCommand = "",
    readinessTimeout = 180,
    workDirectory: "." | "sspks-native" = ".",
): string {
    if (!command.trim() || command.length > 2048 || /[\r\n\0]/.test(command)) {
        throw new Error("请输入一行在前台运行的启动命令。");
    }
    const directory = managedDirectory(dataDirectory);
    const workingPath =
        workDirectory === "sspks-native"
            ? '"$SYNOPKG_PKGDEST/sspks-native"'
            : '"$SYNOPKG_PKGDEST"';
    const startCommand = foregroundCommand(command);
    const probe = readinessCommand.trim();
    if (
        probe &&
        (readinessCommand.length > 2048 || /[\r\n\0]/.test(readinessCommand))
    ) {
        throw new Error("请输入一行就绪检查命令。");
    }
    if (
        probe &&
        (!Number.isInteger(readinessTimeout) ||
            readinessTimeout < 1 ||
            readinessTimeout > 600)
    ) {
        throw new Error("就绪超时须为 1 至 600 秒的整数。");
    }
    const readinessFunctions = probe
        ? readinessScript(probe, readinessTimeout)
        : "";
    const checkExisting = probe
        ? `if running; then
            cd ${workingPath} || exit 1
            wait_for_readiness || report_start_failure
            exit 0
        fi`
        : "running && exit 0";
    const checkNew = probe
        ? `if ! wait_for_readiness; then
            stop_service || true
            report_start_failure
        fi`
        : "sleep 1\n        running";
    const recordStamp = probe
        ? `stamp=$(process_stamp "$pid") || {
            readiness_failure="应用进程在就绪前退出，请查看 service.log。"
            report_start_failure
        }`
        : 'stamp=$(process_stamp "$pid") || exit 1';
    return `#!/bin/sh
set -u
pid_file="$SYNOPKG_PKGVAR/.sspks-service.pid"
export SPK_DATA_DIR="$SYNOPKG_PKGVAR"/${shellLiteral(directory)}

process_stamp() {
    [ -r "/proc/$1/stat" ] || return 1
    IFS= read -r line 2>/dev/null < "/proc/$1/stat" || return 1
    line=\${line##*) }
    set -- $line
    [ "$#" -ge 20 ] && [ "$1" != Z ] || return 1
    shift 19
    printf '%s\\n' "$1"
}

running() {
    [ -f "$pid_file" ] || return 1
    read -r pid stamp < "$pid_file" || return 1
    case "$pid" in ''|*[!0-9]*|0|1) return 1 ;; esac
    [ -n "$stamp" ] && [ "$(process_stamp "$pid")" = "$stamp" ]
}

stop_service() {
    if running; then
        kill -TERM "$pid" || return 1
        for attempt in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15; do
            running || break
            sleep 1
        done
        running && return 1
    fi
    rm -f "$pid_file"
}
${readinessFunctions}
case "\${1:-}" in
    start)
        ${checkExisting}
        umask 077
        mkdir -p "$SPK_DATA_DIR" || exit 1
        cd ${workingPath} || exit 1
        nohup /bin/sh -c ${startCommand} >> "$SYNOPKG_PKGVAR/service.log" 2>&1 </dev/null &
        pid=$!
        ${recordStamp}
        if ! printf '%s %s\\n' "$pid" "$stamp" > "$pid_file"; then
            [ "$(process_stamp "$pid")" != "$stamp" ] || kill -TERM "$pid" 2>/dev/null || true
            exit 1
        fi
        ${checkNew}
        ;;
    stop)
        stop_service
        ;;
    status)
        running || exit 3
        ;;
    *) exit 1 ;;
esac
`;
}

function readinessScript(command: string, timeout: number): string {
    return `
uptime_seconds() {
    read -r uptime remainder < /proc/uptime || return 1
    printf '%s\\n' "\${uptime%%.*}"
}

before_deadline() {
    now=$(uptime_seconds) || return 1
    [ "$now" -lt "$deadline" ]
}

probe_ready() {
    /bin/sh -c ${foregroundCommand(command)} >/dev/null 2>&1 </dev/null &
    probe_pid=$!
    if probe_stamp=$(process_stamp "$probe_pid"); then
        while [ "$(process_stamp "$probe_pid")" = "$probe_stamp" ]; do
            if ! running || ! before_deadline; then
                kill -KILL "$probe_pid" 2>/dev/null || true
                wait "$probe_pid" 2>/dev/null || true
                return 1
            fi
            sleep 1
        done
    fi
    wait "$probe_pid" 2>/dev/null
}

wait_for_readiness() {
    readiness_failure="无法读取系统运行时间。"
    started=$(uptime_seconds) || return 1
    deadline=$((started + ${timeout}))
    while running && before_deadline; do
        if probe_ready && running && before_deadline; then
            return 0
        fi
        before_deadline && sleep 1
    done
    if running; then
        readiness_failure="应用在 ${timeout} 秒内未通过就绪检查，请查看 service.log。"
    else
        readiness_failure="应用进程在就绪前退出，请查看 service.log。"
    fi
    return 1
}

report_start_failure() {
    printf '%s\\n' "$readiness_failure" >&2
    if [ -n "\${SYNOPKG_TEMP_LOGFILE:-}" ]; then
        printf '%s\\n' "$readiness_failure" > "$SYNOPKG_TEMP_LOGFILE"
    fi
    exit 1
}
`;
}
