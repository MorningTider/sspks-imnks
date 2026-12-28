#!/usr/bin/env bash
# 仓库级检查入口。各模块仍然使用原生测试工具，失败立即停止。
set -euo pipefail
cd "$(dirname "$0")/.."

check_module() {
    printf '\n== %s ==\n' "$1"
    case "$1" in
        docs)
            python3 -B -m unittest discover -s tools/docs
            python3 -B tools/docs/check-links.py
            python3 -B tools/docs/roadmap-progress.py --check-local
            ;;
        web)
            (cd web && npm run typecheck && npm test && npm run format:check && npm run build)
            ;;
        server) (cd server && mvn verify) ;;
        worker)
            python3 -IB worker/sspks_acceptance.py --help >/dev/null
            python3 -IB worker/build-worker.py --help >/dev/null
            python3 -B -m unittest discover -s worker
            ;;
        deploy)
            bash -n deploy/deploy.sh
            bash -n examples/precompiled-binary/stage.sh
            sh -n examples/repository-script/.spk/build.sh
            python3 -B -m unittest discover -s deploy
            ;;
        *) printf '未知检查项 %s。请运行 bash tools/check.sh --help\n' "$1" >&2; exit 2 ;;
    esac
}

case "${1:-all}" in
    -h|--help)
        echo "用法  bash tools/check.sh [all | docs web server worker deploy]"
        echo "可指定多个模块。先在 web 运行 npm ci。可选集成测试需要另行准备 Docker 镜像和工具。"
        exit 0 ;;
    all) [[ $# -le 1 ]] || exit 2; set -- docs worker deploy web server ;;
esac
for module in "$@"; do check_module "$module"; done
