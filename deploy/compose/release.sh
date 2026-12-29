#!/usr/bin/env bash
# 由 deploy.sh 调用。用现有 Compose 项目、网络和持久卷，只更新 platform。
set -euo pipefail
umask 077
mode=$1
output=$2
compose() { docker compose -f compose.yaml "$@"; }
compose config --quiet
compose up --help | grep -F -- '--wait-timeout' >/dev/null || { echo "Compose 需要支持 up --wait-timeout" >&2; exit 1; }
docker info --format '{{.ServerVersion}}' >/dev/null || { echo "Docker 引擎不可用" >&2; exit 1; }
if [[ $mode == check ]]; then echo "Compose 配置和 Docker 引擎检查通过。"; exit 0; fi

if [[ -n $output ]]; then
    # 不覆盖运行中容器的镜像标签，也不把 Compose 环境和密钥写入交付物。
    export SSPKS_RELEASE_IMAGE="sspks-platform:$(date -u +%Y%m%d%H%M%S)-$$"
    compose -f deploy/compose/image.yaml build platform
    temp=$(mktemp -d "$(dirname "$output")/.sspks-image.XXXXXX")
    trap 'rm -rf "$temp"' EXIT
    docker image save -o "$temp/platform.tar" "$SSPKS_RELEASE_IMAGE"
    printf '%s\n' "$SSPKS_RELEASE_IMAGE" > "$temp/image"
    (cd "$temp" && shasum -a 256 image platform.tar > SHA256SUMS && shasum -a 256 -c SHA256SUMS)
    [[ ! -e $output && ! -L $output ]]
    mv "$temp" "$output"
    trap - EXIT
    printf '已交付 %s\n' "$output"
    exit 0
fi

lock=deploy/compose/.upgrade.lock
mkdir "$lock" || { echo "已有 Compose 升级任务，请检查 $lock" >&2; exit 1; }
backup=
swapping=0
start() { compose up --no-build --no-deps --pull never --force-recreate --wait --wait-timeout 180 platform; }
finish() {
    local status=$?
    trap - EXIT
    if ((swapping)); then
        if [[ -n $backup ]]; then
            if docker image tag "$backup" "$image" && start; then
                echo "新容器启动失败，已恢复旧镜像并通过健康检查。" >&2
            else
                echo "自动回滚未通过，请检查服务，旧镜像为 ${backup}。" >&2
            fi
        else
            compose stop platform || echo "不能停止首次部署失败的容器，请检查 Compose 服务。" >&2
            echo "首次部署失败，无旧版可回滚，已保留容器和数据卷供排查。" >&2
        fi
        status=1
    fi
    rmdir "$lock"
    exit "$status"
}
trap finish EXIT
image=$(compose config --images)
[[ -n $image && $image != *$'\n'* ]] || { echo "请检查 platform 的唯一镜像标签。" >&2; exit 1; }
container=$(compose ps --all --quiet platform)
if [[ -n $container ]]; then
    [[ $container != *$'\n'* ]] || { echo "检测到多个平台容器，请核实项目。" >&2; exit 1; }
    original=$(docker inspect --format '{{.Image}}' "$container")
    backup="sspks-platform-rollback:${original#sha256:}"
    docker image tag "$original" "$backup"
    echo "保留上一版镜像 $backup"
fi
compose build platform
# 仅传递旧容器中的已安装 JAR，由新镜像读取声明。不能把项目文件或主机凭据写入数据卷。
if [[ -n $container ]]; then
    docker cp "$container:/app/platform.jar" - | tar -xOf - | \
        compose run --rm --no-deps -T platform --previous
fi
swapping=1
start
swapping=0
echo "平台容器已通过健康检查。"
