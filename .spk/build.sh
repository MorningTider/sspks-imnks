#!/bin/sh
set -eu

# 生成用于验证 Worker、静态检查和草稿回传的最小安装包归档。
output=$1
stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT

cat > "$stage/INFO" <<'INFO'
package="SpkWorkerPipelineFixture"
version="1.0-2"
arch="geminilake"
os_min_ver="7.0-40000"
displayname="SPK Worker Pipeline Fixture"
description="Build pipeline acceptance artifact"
maintainer="SPK Platform"
INFO

printf '%s\n' 'SPK Worker pipeline acceptance payload.' > "$stage/README"
tar -czf "$stage/package.tgz" -C "$stage" README
tar -cf "$output" -C "$stage" INFO package.tgz
