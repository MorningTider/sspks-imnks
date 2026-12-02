#!/usr/bin/env bash
set -euo pipefail

if [[ $# -lt 4 || $# -gt 5 ]]; then
    echo "Usage: build-spk.sh CHECKOUT COMMIT_SHA IMAGE_DIGEST_OR_ID OUTPUT_SPK [RECIPE_DIGEST_FILE]" >&2
    exit 2
fi

if [[ $(id -u) -eq 0 ]]; then
    echo "Run builds under the dedicated non-root worker account." >&2
    exit 2
fi

checkout=$1
commit=$2
image=$3
destination=$4
recipe_digest_file=${5:-}

if [[ ! $commit =~ ^[0-9a-f]{40}$ ]] ||
    [[ ! $image =~ ^[a-z0-9][a-z0-9./:_-]*@sha256:[0-9a-f]{64}$ && ! $image =~ ^sha256:[0-9a-f]{64}$ ]]; then
    echo "Use a full Git commit SHA and a digest-pinned image." >&2
    exit 2
fi

if [[ -e "$destination" || -L "$destination" ]]; then
    echo "The output must be a new file." >&2
    exit 2
fi

git -C "$checkout" cat-file -e "$commit^{commit}"
docker image inspect "$image" >/dev/null
container_user="$(id -u):$(id -g)"
security_options=$(docker info --format '{{json .SecurityOptions}}')
if [[ "$security_options" == *'"name=rootless"'* ]]; then
    # 无根 Docker 将容器的 UID 0 映射到宿主 Worker 账号。
    container_user=0:0
fi

job=$(mktemp -d "${TMPDIR:-/tmp}/sspks-job.XXXXXXXX")
container=
cleanup() {
    if [[ -n "$container" ]]; then
        docker rm -f "$container" >/dev/null 2>&1 || true
    fi
    rm -rf -- "$job"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

mkdir "$job/source" "$job/output"
git -C "$checkout" archive --format=tar "$commit" | tar -xf - -C "$job/source"
if [[ ! -f "$job/source/.spk/build.sh" || -L "$job/source/.spk" || -L "$job/source/.spk/build.sh" ]]; then
    echo "The selected commit must provide .spk/build.sh." >&2
    exit 2
fi

if [[ -n "$recipe_digest_file" ]]; then
    recipe_checksum=$(sha256sum "$job/source/.spk/build.sh")
fi

container=$(docker create \
    --pull never \
    --platform linux/amd64 \
    --network none \
    --read-only \
    --cap-drop ALL \
    --security-opt no-new-privileges \
    --user "$container_user" \
    --cpus 1 \
    --memory 1g \
    --memory-swap 1g \
    --pids-limit 128 \
    --ulimit fsize=536870912:536870912 \
    --log-driver local --log-opt max-size=1m --log-opt max-file=1 --log-opt compress=false \
    --tmpfs /tmp:rw,nosuid,nodev,size=256m \
    --mount "type=bind,src=$job/source,dst=/source,readonly" \
    --mount "type=bind,src=$job/output,dst=/output" \
    --workdir /source \
    --entrypoint /bin/sh \
    "$image" /source/.spk/build.sh /output/package.spk)

# 正常超时或收到终止信号时，退出处理会删除构建容器。
docker start "$container" >/dev/null
for (( remaining=900; remaining>0; remaining-- )); do
    result=$(docker inspect --format '{{.State.Running}} {{.State.ExitCode}}' "$container")
    if [[ "$result" != 'true 0' ]]; then
        break
    fi
    sleep 1
done
if [[ "$result" != 'false 0' ]]; then
    docker logs --tail 30 "$container" >&2 || true
    echo "Build container failed or exceeded 900 seconds: $result" >&2
    exit 1
fi

artifact="$job/output/package.spk"
if [[ ! -f "$artifact" || -L "$artifact" || ! -s "$artifact" ]]; then
    echo "The build must produce a regular, nonempty package.spk." >&2
    exit 1
fi

# 硬链接以原子方式拒绝覆盖，暂存文件与目标位于同一文件系统。
pending=$(mktemp "${destination}.part.XXXXXXXX")
trap 'rm -f -- "$pending"; cleanup' EXIT
cat "$artifact" > "$pending"
ln -- "$pending" "$destination"

if [[ -n "$recipe_digest_file" ]]; then
    printf '%s\n' "${recipe_checksum%% *}" >"$recipe_digest_file"
fi
