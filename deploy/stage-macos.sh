#!/usr/bin/env bash
# 在空目录中收集同一工作区已构建的 JAR、前端和执行端文件。
set -euo pipefail
umask 077
if [[ $# -lt 1 || $# -gt 2 || -e "$1" ]]; then
    echo "Usage: bash deploy/stage-macos.sh NEW_DIRECTORY [MONITORS_JSON]" >&2
    exit 2
fi
mkdir -p "$1"/{runtime,web}
stage=$(cd "$1" && pwd)
if [[ $# == 2 ]]; then
    cp "$2" "$stage/runtime/initial-monitors.json"
fi
cd "$(dirname "$0")/.."
jars=(server/target/spk-platform-*.jar)
[[ ${#jars[@]} == 1 && -s "${jars[0]}" && -s web/dist/index.html ]]
cp "${jars[0]}" "$stage/runtime/platform.jar"
cp deploy/{sspks_backup,sspks_recovery}.py "$stage/runtime/"
mkdir "$stage/nas-tools"
cp deploy/{sspks_agent.py,sspks_test_plan.py,verify_dsm_menu.mjs,channel-*-mtls.conf} server/src/main/resources/device/{inventory,paths}.sh server/src/main/resources/acceptance/execute.py "$stage/nas-tools/"
cp deploy/upgrade-macos.sh deploy/Upgrade.command "$stage/"
chmod 700 "$stage/Upgrade.command"
cp -R web/dist/. "$stage/web/"
cp worker/{build-worker.py,acceptance-extensions.json,sspks_*.py,sspks_*.sh,build-spk.sh,build-application.sh,package-spk.py,default-package-icon-*.png} "$stage/runtime/"
cp server/src/main/resources/upgrade-contracts.json deploy/bookorbit/{verify_schema_upgrade,native_probe}.py "$stage/runtime/"
chmod 700 "$stage/runtime/"*.sh "$stage/runtime/package-spk.py"
git rev-parse HEAD > "$stage/runtime/revision"
cd "$stage"
python3 -B runtime/sspks_upgrade_contract.py --check-runtime
python3 -B runtime/build-worker.py --help >/dev/null
bash -n upgrade-macos.sh
bash -n Upgrade.command
for module in runtime/sspks_*.sh runtime/build-spk.sh; do bash -n "$module"; done
bash runtime/build-spk.sh --check-runtime
bash -n runtime/build-application.sh
# 修订文件标识基线，清单标识实际文件，包括工作区尚未提交的改动。
find runtime web nas-tools upgrade-macos.sh Upgrade.command -type f -print | LC_ALL=C sort | while IFS= read -r file; do
    shasum -a 256 "$file"
done > SHA256SUMS
shasum -a 256 -c SHA256SUMS >/dev/null
shasum -a 256 SHA256SUMS
