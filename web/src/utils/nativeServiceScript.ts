function shellLiteral(value: string): string {
    return "'" + value.replaceAll("'", "'\\''") + "'";
}

export function nativeServiceScript(
    command: string,
    dataDirectory: string,
): string {
    if (!command.trim() || command.length > 2048 || /[\r\n\0]/.test(command)) {
        throw new Error("请输入一行在前台运行的启动命令。");
    }
    const directory = dataDirectory.trim() || "data";
    if (
        !/^[A-Za-z0-9_][A-Za-z0-9_.-]*(?:\/[A-Za-z0-9_][A-Za-z0-9_.-]*)*$/.test(
            directory,
        )
    ) {
        throw new Error(
            "持久化子目录须使用相对路径，例如 data 或 app/config。",
        );
    }
    const startCommand = shellLiteral("exec " + command.trim());
    return `#!/bin/sh
set -u
pid_file="$SYNOPKG_PKGVAR/.sspks-service.pid"
export SPK_DATA_DIR="$SYNOPKG_PKGVAR"/${shellLiteral(directory)}

process_stamp() {
    [ -r "/proc/$1/stat" ] || return 1
    IFS= read -r line < "/proc/$1/stat" || return 1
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

case "\${1:-}" in
    start)
        running && exit 0
        umask 077
        mkdir -p "$SPK_DATA_DIR" || exit 1
        cd "$SYNOPKG_PKGDEST" || exit 1
        nohup /bin/sh -c ${startCommand} >> "$SYNOPKG_PKGVAR/service.log" 2>&1 </dev/null &
        pid=$!
        stamp=$(process_stamp "$pid") || exit 1
        printf '%s %s\\n' "$pid" "$stamp" > "$pid_file" || exit 1
        sleep 1
        running
        ;;
    stop)
        if running; then
            kill -TERM "$pid" || exit 1
            for attempt in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15; do
                running || break
                sleep 1
            done
            running && exit 1
        fi
        rm -f "$pid_file"
        ;;
    status)
        running || exit 3
        ;;
    *) exit 1 ;;
esac
`;
}
