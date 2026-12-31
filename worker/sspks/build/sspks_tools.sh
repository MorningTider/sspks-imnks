#!/usr/bin/env bash
# Probe the actual client container before any project script runs.
set -euo pipefail
work=$PWD
cd /tmp
IFS=';' read -r -a tools <<< "$SPK_TOOLCHAIN_LOCK"
if [[ ${SPK_SCRIPT_TOOLS:-} == 1 ]]; then
    # Keep the approved script's environment and archive layout unchanged.
    unset SPK_TOOLCHAIN_LOCK SPK_SCRIPT_TOOLS
else
    export COREPACK_ENABLE_NETWORK=0 GOTOOLCHAIN=local
    case ";$SPK_TOOLCHAIN_LOCK;" in
        *';cmake='*) export PATH="/dependency-cache/cmake/bin:$PATH" ;;
        *';composer='*)
            export PATH="/dependency-cache/tools:$PATH" COMPOSER_DISABLE_NETWORK=1
            export COMPOSER_HOME=/tmp/sspks-composer
            ;;
        *';dotnet='*) export DOTNET_CLI_TELEMETRY_OPTOUT=1 DOTNET_NOLOGO=1 DOTNET_SKIP_FIRST_TIME_EXPERIENCE=1 ;;
    esac
fi
if [[ -n ${SPK_TOOLCHAIN_LOCK:-} && -f /sspks-manager.tgz ]]; then
    directory=$(mktemp -d /output/tools.XXXXXXXX)
    tar -xzf /sspks-manager.tgz --no-same-owner --no-same-permissions --strip-components=1 -C "$directory"
    mkdir "$directory/commands"
    case ";$SPK_TOOLCHAIN_LOCK;" in
        *';pnpm='*)
            program=pnpm
            entry=bin/pnpm.cjs
            if [[ ${SPK_MANAGER_NATIVE:-} == 1 ]]; then entry=pnpm; fi
            ;;
        *';yarn='*) program=yarn; entry=bin/yarn.js ;;
        *';npm='*) program=npm; entry=bin/npm-cli.js ;;
        *) exit 2 ;;
    esac
    ln -s "$directory/$entry" "$directory/commands/$program"
    chmod +x "$directory/$entry"
    export PATH="$directory/commands:$PATH"
fi

probe() {
    if [[ -n ${SPK_MANAGED_PROBE:-} ]]; then
        [[ "$1" =~ ^[a-z][a-z0-9_-]{0,24}$ ]] || exit 2
        # Resolve an actual executable from the approved container, never a shell builtin or repository path.
        local binary
        binary=$(type -P "$1") || exit 2
        [[ "$binary" == /* && "$binary" != /source/* ]] || exit 2
        case "$SPK_MANAGED_PROBE" in
            long) "$binary" --version ;;
            short) "$binary" -version ;;
            version) "$binary" version ;;
            *) exit 2 ;;
        esac
        return
    fi
    case "$1" in
        node|npm|pnpm|yarn|cargo|git|bash|docker) "$1" --version ;;
        buildx) docker buildx version ;;
        python) python3 --version ;;
        jdk) javac -version ;;
        maven) mvn -B -v ;;
        gradle) gradle --offline --version ;;
        go) go version ;;
        rust) rustc --version ;;
        gcc) gcc -dumpfullversion ;;
        cmake|dotnet) "$1" --version ;;
        php) php -r 'echo PHP_VERSION;' ;;
        composer) composer --no-ansi --no-plugins --version ;;
        *) exit 2 ;;
    esac
}

# A managed compiler must identify itself or return a bare release number.
# Accept build details like "Crystal 1.12.0 [hash]" but never truncate a suffix.
managed_version() (
    shopt -s nocasematch
    local first=${2%%$'\n'*}
    local pattern="^[[:blank:]]*($1[[:blank:]]+)?(version[[:blank:]]+)?v?([0-9]{1,8}(\.[0-9]{1,8}){0,3})([[:blank:]]+(\[[^]]+\]|\([^)]+\)))*[[:blank:]]*$"
    [[ "$first" =~ $pattern ]] || return 1
    local release=${BASH_REMATCH[3]}
    [[ "$release" == *.* || ( "$first" == "$2" && -z ${BASH_REMATCH[5]} ) ]] || return 1
    printf '%s' "$release"
)

for pair in "${tools[@]:1}"; do
    name=${pair%=*}
    expected=${pair#*=}
    if ! result=$(probe "$name" 2>&1); then
        echo "Missing or unusable locked tool: $name $expected. ${result:0:250}" >&2
        exit 2
    fi
    if [[ -z ${SPK_MANAGED_PROBE:-} && "$name" == gradle ]]; then result=$(grep '^Gradle ' <<< "$result"); fi
    if [[ -z ${SPK_MANAGED_PROBE:-} && "$name" == composer ]]; then result=$(grep '^Composer version ' <<< "$result"); fi
    if [[ -z ${SPK_MANAGED_PROBE:-} && "$name" == maven ]]; then result=$(grep 'Apache Maven ' <<< "$result" | sed -E 's/\x1B\[[0-9;]*m//g'); fi
    if [[ -n ${SPK_MANAGED_PROBE:-} ]]; then
        if ! actual=$(managed_version "$name" "$result"); then
            echo "Could not verify version of $name." >&2
            exit 2
        fi
    elif [[ "$result" =~ ([0-9]+(\.[0-9]+)+) ]]; then
        actual=${BASH_REMATCH[1]}
    else
        echo "Could not verify version of $name." >&2
        exit 2
    fi
    if [[ -z ${SPK_MANAGED_PROBE:-} && "$name" == jdk && "$actual" == 1.8.* ]]; then actual=${actual#1.}; fi
    if [[ "$actual" != "$expected" && ( "$actual" != "$expected".* || ( -n ${SPK_MANAGED_PROBE:-} && "$expected" == *.*.* ) ) ]]; then
        echo "Tool version mismatch: $name $actual, expected $expected." >&2
        exit 2
    fi
    echo "Verified $name $actual"
done
unset SPK_MANAGED_PROBE

# Use the locked SDK's own package reader for signed NuGet content. Run before
# loading project files, in a separate directory inside the offline container.
if [[ ";${SPK_TOOLCHAIN_LOCK:-};" == *';dotnet='* && -s /dependency-cache/.sspks-nuget-content ]]; then
    checkdir=$(mktemp -d /tmp/nuget-check.XXXXXXXX)
    cd "$checkdir"
    sdk=$(dotnet --version)
    [[ "$sdk" =~ ^([0-9]+)\. ]] || exit 2
    major=${BASH_REMATCH[1]}
    (( major >= 6 )) || { echo "Signed dependency checks require .NET SDK 6 or newer." >&2; exit 2; }
    export VerifiedSdkMajor="$major"
    cat >Verify.csproj <<'XML'
<Project Sdk="Microsoft.NET.Sdk">
  <PropertyGroup>
    <OutputType>Exe</OutputType><TargetFramework>net$(VerifiedSdkMajor).0</TargetFramework>
    <NuGetAudit>false</NuGetAudit><UseAppHost>false</UseAppHost>
  </PropertyGroup>
  <ItemGroup>
    <Reference Include="NuGet.Packaging" HintPath="$(MSBuildBinPath)/NuGet.Packaging.dll"/>
    <Reference Include="NuGet.Frameworks" HintPath="$(MSBuildBinPath)/NuGet.Frameworks.dll"/>
    <Reference Include="NuGet.Common" HintPath="$(MSBuildBinPath)/NuGet.Common.dll"/>
  </ItemGroup>
</Project>
XML
    cat >Program.cs <<'CS'
using System;
using System.IO;
using System.Threading;
using NuGet.Packaging;
foreach (var line in File.ReadLines("/dependency-cache/.sspks-nuget-content"))
{
    var fields = line.Split(' ');
    if (fields.Length != 2 || fields[0] != Path.GetFileName(fields[0])) return 2;
    using var source = File.OpenRead(Path.Combine("/dependency-cache/nuget", fields[0]));
    using var reader = new PackageArchiveReader(source);
    if (reader.GetContentHash(CancellationToken.None, () => "") != fields[1])
    {
        Console.Error.WriteLine("NuGet lock content hash mismatch: " + fields[0]);
        return 2;
    }
}
Console.WriteLine("Verified NuGet content hashes against packages.lock.json");
return 0;
CS
    dotnet restore --source "$checkdir" >/dev/null
    dotnet run --no-restore
fi
cd "$work"
if [[ -n ${SPK_TOOLCHAIN_LOCK:-} ]]; then
    case ";$SPK_TOOLCHAIN_LOCK;" in
        *';cmake='*)
            if [[ -d /dependency-cache/sources ]]; then
                cmake() {
                    local directory
                    local -a options=()
                    if [[ ${1:-} == -S ]]; then
                        options+=(-DFETCHCONTENT_FULLY_DISCONNECTED=ON)
                        for directory in /dependency-cache/sources/*; do
                            options+=("-DFETCHCONTENT_SOURCE_DIR_${directory##*/}=$directory")
                        done
                    fi
                    command cmake "$@" "${options[@]}"
                }
                export -f cmake
            fi
            ;;
        *';composer='*)
            if [[ -f /dependency-cache/composer.lock ]]; then
                [[ -f composer.lock && ! -L composer.lock ]] || exit 2
                cp /dependency-cache/composer.lock composer.lock
            elif [[ -f /dependency-cache/.sspks-composer.json ]]; then
                [[ ! -e composer.lock && ! -L composer.lock ]] || exit 2
                solver=$(mktemp -d /tmp/sspks-composer.XXXXXXXX)
                export COMPOSER="$solver/composer.json"
                cp /dependency-cache/.sspks-composer.json "$COMPOSER"
                composer update --no-install --no-dev --no-plugins --no-scripts --no-audit --no-interaction
                test -s "$solver/composer.lock"
            fi
            ;;
    esac
fi
exec /bin/bash /build-application.sh "$@"
