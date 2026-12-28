#!/usr/bin/env bash
# 从仓库任意位置启动。真实升级操作和回滚由对应发行包中的入口执行。
set -euo pipefail
umask 077

usage() {
    cat <<'HELP'
用法  deploy/deploy.sh <macos|systemd|compose> [选项]

  macos      用原安装账号升级本机 LaunchDaemon，保留配置和数据
  systemd    升级本机 /opt/sspks-platform，切换服务时需要管理员权限
  compose    构建并启动或更新平台容器，沿用项目和持久卷

  --package 新目录   仅交付 macOS 目录、systemd 压缩包或 Compose 镜像
  --skip-build       复用工作区 server/target 与 web/dist，仅限 macos、systemd
  --monitors 文件    macOS 可选公开上游检测清单
  --check            验证所选动作的前置条件，不构建或停服
  --dry-run          仅打印计划，不要求目标系统或工具已安装
  -h, --help         显示帮助

不加 --package、--check 或 --dry-run 会直接在本机执行。
示例  deploy/deploy.sh macos --package /tmp/sspks-release --skip-build
      deploy/deploy.sh systemd --check
      deploy/deploy.sh compose --dry-run
HELP
}
fail() { printf '部署中止 · %s\n' "$*" >&2; exit 1; }
invalid() { printf '参数错误 · %s\n' "$*" >&2; usage >&2; exit 2; }
require_commands() {
    local cmd
    for cmd in "$@"; do command -v "$cmd" >/dev/null || fail "缺少命令 $cmd"; done
}
absolute() {
    if [[ $1 = /* ]]; then printf '%s\n' "$1"; else printf '%s/%s\n' "$PWD" "$1"; fi
}

target=${1:-}
case "$target" in
    macos|systemd|compose) shift ;;
    -h|--help) usage; exit 0 ;;
    *) invalid "请指定 macos、systemd 或 compose" ;;
esac
mode=apply
output=
monitors=
skip=0
while (( $# )); do
    case "$1" in
        --check|--dry-run)
            [[ $mode == apply ]] || invalid "检查和预览只能选择一项"
            mode=${1#--} ;;
        --skip-build) skip=1 ;;
        --package|--monitors)
            [[ -n ${2:-} && $2 != -* ]] || invalid "$1 需要路径"
            if [[ $1 == --package ]]; then
                [[ -z $output ]] || invalid "只允许一个交付目录"
                output=$(absolute "$2")
            else
                [[ -z $monitors ]] || invalid "只允许一份检测清单"
                monitors=$(absolute "$2")
            fi
            shift ;;
        -h|--help) usage; exit 0 ;;
        *) invalid "未知选项 $1" ;;
    esac
    shift
done
[[ $target == macos || -z $monitors ]] || invalid "--monitors 仅适用于 macos"
[[ $target != compose || $skip == 0 ]] || invalid "compose 通过 Dockerfile 构建，不读取本地 JAR"
repo=$(cd -P "$(dirname "$0")/.." && pwd)
cd "$repo"
app=${SSPKS_HOME:-$HOME/Library/Application Support/SSPKS Platform}
case "$target" in
    macos) plan="macOS · 工作区 → 校验交付目录"; action="检查活动任务 → 备份旧版 → 切换 LaunchDaemon → 核验健康和静态资源" ;;
    systemd) plan="Linux systemd · Git HEAD → 校验发行归档"; action="锁定升级 → 备份旧版 → 等待 Worker → 切换服务 → 核验健康和静态资源" ;;
    compose) plan="Compose · 构建平台镜像"; action="保留旧镜像 → 更新平台容器 → 等待健康检查" ;;
esac
if ((skip)); then plan="$target · 复用工作区 JAR、前端和 Worker → 校验发行内容"; fi
if [[ -n $output ]]; then action="仅输出 ${output}，不修改服务"; fi
printf '%s → %s\n' "$plan" "$action"
if [[ $mode == dry-run ]]; then exit 0; fi

if [[ -n $output ]]; then
    [[ ! -e $output && ! -L $output ]] || fail "交付目录必须尚未创建"
    parent=$(dirname "$output")
    [[ -d $parent && -w $parent ]] || fail "上级目录不存在或不可写"
    parent=$(cd -P "$parent" && pwd)
    case "$parent/" in
        "$repo/web/"*|"$repo/server/"*|"$repo/worker/"*|"$repo/deploy/"*)
            fail "请将交付目录放到源码和构建目录之外" ;;
    esac
fi
if [[ $target == compose ]]; then
    require_commands docker
    if [[ -n $output ]]; then require_commands shasum; fi
    exec bash deploy/compose/release.sh "$mode" "$output"
fi

require_commands git python3 shasum tar
git rev-parse --verify HEAD >/dev/null || fail "需要有效的 Git 修订"
for script in deploy/{macos,systemd,common}/*.sh deploy/macos/Upgrade.command; do bash -n "$script"; done
python3 -B deploy/tests/test_worker_generic.py -q
python3 -B worker/build-worker.py --help >/dev/null
if ((skip)); then
    python3 -B deploy/common/check-release.py --artifacts
else
    require_commands mvn npm node
    mvn -v | grep -E 'Java version: 21[.,]' >/dev/null || fail "Maven 需使用 JDK 21"
    node -e 'process.exit(Number(process.versions.node.split(".")[0]) >= 18 ? 0 : 1)' || fail "请安装 Node.js 18 或更高版本"
fi
if [[ -n $monitors ]]; then python3 -B deploy/common/check-release.py --monitors "$monitors"; fi
if [[ -z $output ]]; then
    require_commands curl
    case "$target" in
        macos)
            [[ $(uname -s) == Darwin && $EUID != 0 ]] || fail "请在目标 Mac 上使用原安装账号，勿以 root 身份构建"
            require_commands launchctl sqlite3 sudo
            [[ -s "$app/runtime/platform.jar" && -x "$app/venv/bin/python" && -d "$app/web" &&
               -f "$app/data/platform.db" && -w $app ]] || fail "找不到可升级的工作台，请核对 SSPKS_HOME 和安装账号"
            for unit in platform worker; do
                launchctl print "system/com.morningtider.sspks.$unit" >/dev/null || fail "未加载 $unit 服务"
            done
            "$app/venv/bin/python" -B worker/build-worker.py --help >/dev/null
            parent=$app ;;
        systemd)
            [[ $(uname -s) == Linux ]] || fail "需在 Linux 上执行 systemd 升级"
            require_commands flock realpath systemctl sha256sum
            [[ -f /opt/sspks-platform/platform.jar && -d /opt/sspks-platform/web ]] || fail "未找到现有 systemd 安装"
            systemctl is-active --quiet sspks-platform.service || fail "工作台服务未运行"
            if ((EUID != 0)); then require_commands sudo; fi
            parent=${TMPDIR:-/tmp} ;;
    esac
fi
if [[ $mode == check ]]; then echo "前置检查通过，未构建或切换服务。"; exit 0; fi

work=$(mktemp -d "$parent/.sspks-release.XXXXXX")
trap 'rm -rf "$work"' EXIT
release="$work/release"
if [[ $target == macos ]]; then
    if ((!skip)); then
        mvn -B -f server/pom.xml clean package
        (cd web && npm ci && npm run build)
    fi
    bash deploy/macos/stage-macos.sh "$release" ${monitors:+"$monitors"}
else
    SSPKS_STAGE_WORKTREE=$skip bash deploy/systemd/package-systemd.sh "$release"
fi
if [[ -n $output ]]; then
    [[ ! -e $output && ! -L $output ]] || fail "交付目录已存在"
    mv "$release" "$output"
    printf '已交付 %s\n' "$output"
elif [[ $target == macos ]]; then
    bash "$release/upgrade-macos.sh" "$release"
else
    archives=("$release"/sspks-systemd-*.tar.gz)
    [[ ${#archives[@]} == 1 && -s ${archives[0]} ]] || fail "未生成唯一的 systemd 发行包"
    if (( EUID == 0 )); then
        bash deploy/systemd/upgrade-systemd.sh "${archives[0]}"
    else
        sudo env "SERVER_PORT=${SERVER_PORT:-${PORT:-8090}}" bash deploy/systemd/upgrade-systemd.sh "${archives[0]}"
    fi
fi
