#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
    echo "Usage: bash package-systemd.sh /path/to/output-directory" >&2
    exit 2
fi

mkdir -p "$1"
output_dir=$(cd "$1" && pwd)
repo_dir=$(git -C "$(dirname "${BASH_SOURCE[0]}")" rev-parse --show-toplevel)
revision=$(git -C "$repo_dir" rev-parse HEAD)
workspace=$(mktemp -d)
trap 'rm -rf "$workspace"' EXIT
mkdir "$workspace/source" "$workspace/release"
git -C "$repo_dir" archive "$revision" platform | tar -xf - -C "$workspace/source"
platform_dir="$workspace/source/platform"
release_dir="$workspace/release"

mvn -f "$platform_dir/server/pom.xml" package
(
    cd "$platform_dir/web"
    npm ci
    npm run build
)

cp "$platform_dir/server/target/spk-platform-0.1.0-SNAPSHOT.jar" "$release_dir/platform.jar"
worker_files=(build-worker.py build-spk.sh build-application.sh package-spk.py)
worker_assets=(default-package-icon-64.png default-package-icon-256.png)
deployment_files=(
    upgrade-systemd.sh
    sspks-platform.service
    sspks-build-worker.service
    sspks-build-worker.timer
    nginx-public-source.conf
    nginx-legacy-source.conf
    nginx-acceptance-source.conf
    verify-dsm-source.py
    import-legacy.py
)
for file in "${worker_files[@]}" "${worker_assets[@]}" "${deployment_files[@]}"; do
    cp "$platform_dir/deploy/$file" "$release_dir/"
done
COPYFILE_DISABLE=1 tar --no-xattrs -czf "$release_dir/web.tar.gz" -C "$platform_dir/web/dist" .
printf '%s\n' "$revision" > "$release_dir/revision"

release_files=(platform.jar web.tar.gz revision "${worker_files[@]}" "${worker_assets[@]}" "${deployment_files[@]}")
archive="sspks-systemd-${revision:0:12}.tar.gz"
(
    cd "$release_dir"
    shasum -a 256 "${release_files[@]}" > SHA256SUMS
    shasum -a 256 -c SHA256SUMS
    COPYFILE_DISABLE=1 tar --no-xattrs -czf "$workspace/$archive" "${release_files[@]}" SHA256SUMS
)
cp "$workspace/$archive" "$output_dir/$archive"
printf '%s\n' "$output_dir/$archive"
