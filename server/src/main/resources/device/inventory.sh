# 仅读取受信设备的系统信息。INFO 是数据文件，不能作为 shell 脚本执行。
export PATH=/usr/syno/bin:/usr/syno/sbin:/usr/bin:/usr/sbin:/bin:/sbin
export LC_ALL=C
field() {
    awk -F= -v key="$1" '$1==key { sub("^[^=]*=", ""); gsub(/^[ \t"]+|[ \t"]+$/, ""); gsub(/[|\r\t]/, " "); print; exit }' "$2"
}
[ -r /etc.defaults/synoinfo.conf ] && [ -r /etc.defaults/VERSION ] &&
    [ -r /var/packages ] && [ -x /var/packages ] || exit 77
model=$(field unique /etc.defaults/synoinfo.conf)
major=$(field majorversion /etc.defaults/VERSION)
minor=$(field minorversion /etc.defaults/VERSION)
build=$(field buildnumber /etc.defaults/VERSION)
printf 'DSM|%s|%s.%s-%s\n' "$model" "$major" "$minor" "$build"

# 未指定安装卷时采用所有卷的保守下界，有卷不可读时留空。
space=''
for volume in /volume[0-9]*; do
    [ -d "$volume" ] || continue
    available=$(df -Pk "$volume" | awk 'NR==2 && $4~/^[0-9]+$/ { print $4 }')
    if [ -z "$available" ]; then space=''; break; fi
    if [ -z "$space" ] || [ "$available" -lt "$space" ]; then space=$available; fi
done
printf 'SPACE|%s\n' "$space"

# 从内核读取监听套接字的端口和所有者。信息缺失时不把端口视为空闲。
complete=1
for table in /proc/net/tcp /proc/net/tcp6; do
    if [ "$table" = /proc/net/tcp6 ] && [ ! -e "$table" ]; then continue; fi
    awk 'FNR==1 { if ($2!="local_address") exit 1; next }
        NF<10 { exit 1 }
        $4=="0A" { split($2,a,":"); printf "TCP|%s|%s\n",a[2],$8 }
        END { if (NR==0) exit 1 }' "$table" || complete=0
done
printf 'PORTS|%s\n' "$complete"

for item in /var/packages/*; do
    [ -d "$item" ] || continue
    [ -x "$item" ] || exit 77
    [ -e "$item/INFO" ] || continue
    [ -r "$item/INFO" ] || exit 77
    pkg=$(basename "$item")
    case "$pkg" in -*|*[!A-Za-z0-9_.-]*) exit 65;; esac
    [ "$(field package "$item/INFO")" = "$pkg" ] || exit 65
    version=$(field version "$item/INFO")
    name=$(field displayname "$item/INFO")
    status=UNKNOWN
    active=$(systemctl is-active "pkgctl-$pkg.service" </dev/null 2>/dev/null)
    case "$active" in
        active) status=RUNNING ;;
        inactive|failed) status=STOPPED ;;
        *)
            reply=$(synopkg status "$pkg" </dev/null 2>/dev/null)
            case "$reply" in
                *'"status":"running"'*|*" is running"*) status=RUNNING ;;
                *'"status":"stopped"'*|*'"status":"stop"'*|*" is stopped"*|*" is not running"*) status=STOPPED ;;
            esac ;;
    esac
    uid=''
    if [ -r "$item/conf/privilege" ] &&
        grep -Eq '"run-as"[[:space:]]*:[[:space:]]*"package"' "$item/conf/privilege" &&
        ! grep -Eq '"(username|user)"[[:space:]]*:' "$item/conf/privilege"; then
        uid=$(id -u "$pkg" 2>/dev/null)
    fi
    printf 'PKG|%s|%s|%s|%s|%s\n' "$pkg" "$name" "$version" "$status" "$uid"
done
printf 'END\n'
