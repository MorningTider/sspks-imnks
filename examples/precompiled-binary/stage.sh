#!/usr/bin/env bash
# 在构建步骤中指定依赖文件名、归档内的程序路径和许可证路径。
set -euo pipefail
: "${ARCHIVE:?}" "${PROGRAM:?}" "${LICENSE_FILE:?}"
[[ "$ARCHIVE" =~ ^[a-zA-Z0-9][a-zA-Z0-9._+-]*$ ]]
archive="/dependency-cache/$ARCHIVE"
mkdir app
extract_member() {
    # 只收取指定成员的内容，不在工作区还原归档内的路径、权限或链接。
    tar -xOf "$archive" -- "$1" > "$2"
    test -s "$2"
}
extract_member "$PROGRAM" app/program
extract_member "$LICENSE_FILE" app/LICENSE
chmod 0755 app/program
