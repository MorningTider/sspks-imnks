#!/bin/bash
# Finder 启动时工作目录不固定。仅适用于已安装的工作台。
set -euo pipefail
cd -P "$(dirname "$0")"
app="${SSPKS_HOME:-$HOME/Library/Application Support/SSPKS Platform}"
if [[ ! -f "$app/runtime/platform.jar" || ! -d "$app/web" ]]; then
    echo "未找到已安装的工作台。请在运行工作台的 Mac 上用原安装账号启动。" >&2
    exit 1
fi
echo "正在校验升级包并检查任务。若有任务正在执行或排队，升级会停止。"
shasum -a 256 -c SHA256SUMS >/dev/null
echo "目标目录 $app"
echo "升级版本 $(cat runtime/revision)"
exec /bin/bash ./upgrade-macos.sh .
