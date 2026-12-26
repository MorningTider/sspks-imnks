# SSH exec command. The pairing payload stays on stdin for the selected interpreter.
PATH=/usr/bin:/bin
export PATH
probe='
import sys
if sys.version_info < (3, 8):
    sys.exit(19)
import argparse, base64, contextlib, fcntl, getpass, hashlib, http.client, importlib.util
import errno, ipaddress, json, os, pathlib, socket, re, secrets, signal, ssl, stat, subprocess, tempfile, time, urllib.parse
ssl.create_default_context().minimum_version = ssl.TLSVersion.TLSv1_2
if not (ssl.HAS_TLSv1_2 and sys.executable and os.O_NOFOLLOW and fcntl.flock):
    sys.exit(20)
'

# Never rely on interactive shell aliases or search user-writable PATH entries.
status=10
for directory in /usr/bin /bin /usr/local/bin /usr/syno/bin \
    /usr/local/[Pp]ython3*/bin /var/packages/[Pp]ython3*/target/bin \
    /var/packages/[Pp]ython3*/target/usr/bin /var/packages/[Pp]ython3*/target/usr/local/bin \
    /var/packages/[Pp]ython3*/target/usr/local/[Pp]ython3*/bin
do
    [ -d "$directory" ] || continue
    suffix=$directory
    while [ "${suffix#*/[Pp]ython3}" != "$suffix" ]; do
        suffix=${suffix#*/[Pp]ython3}
        case "${suffix%%/*}" in *[!0-9._]*) continue 2 ;; esac
    done
    for interpreter in "$directory"/python3 "$directory"/python3.[0-9]*; do
        [ -f "$interpreter" ] || continue
        # Skip helpers such as python3.12-config.
        name=${interpreter##*/}
        case "$name" in
            python3) ;;
            *) case "${name#python3.}" in *[!0-9]*) continue ;; esac ;;
        esac
        if [ ! -x "$interpreter" ]; then
            [ "$status" != 10 ] || status=21
            continue
        fi
        if "$interpreter" -I -S -B -c "$probe" </dev/null >/dev/null 2>&1; then
            exec "$interpreter" -I -S -B -
        else
            case "$?" in
                19) [ "$status" = 20 ] || status=19 ;;
                *) status=20 ;;
            esac
        fi
    done
done
exit "$status"
