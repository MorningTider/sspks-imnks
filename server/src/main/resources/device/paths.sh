# $1 为已校验的套件 ID，其余参数均为独立引用的相对路径。
export PATH=/usr/syno/bin:/usr/syno/sbin:/usr/bin:/usr/sbin:/bin:/sbin
export LC_ALL=C
set -f
pkg=$1
shift
root=/var/packages/$pkg/var
priv=/var/packages/$pkg/conf/privilege
uid=''
if [ -r "$priv" ] && grep -Eq '"run-as"[[:space:]]*:[[:space:]]*"package"' "$priv" &&
    ! grep -Eq '"(username|user)"[[:space:]]*:' "$priv"; then
    uid=$(id -u "$pkg" 2>/dev/null)
fi
accessible() {
    [ -n "$uid" ] && [ "$uid" != 0 ] && [ -r "$1" ] || return 1
    if [ -d "$1" ]; then [ -x "$1" ] || return 1; fi
    # 只认可套件账号所有且具有所需属主权限的路径。不能从登录用户权限推断服务权限。
    mode=$(stat -Lc '%u:%A' "$1" 2>/dev/null)
    case "$mode" in
        "$uid":dr?x*|"$uid":dr?s*|"$uid":-r*) return 0;;
        *) return 1;;
    esac
}
inspect() {
    [ -d "$root" ] && [ -x "$root" ] || { echo UNKNOWN; return; }
    current=$root
    verified=1
    writable=1
    accessible "$current" || verified=0
    IFS=/
    set -- $1
    unset IFS
    for part do
        [ -d "$current" ] && [ -x "$current" ] || { echo UNKNOWN; return; }
        current=$current/$part
        if [ -L "$current" ]; then echo UNSAFE; return; fi
        if [ ! -e "$current" ]; then echo MISSING; return; fi
        # 解析实际路径后核查挂载目录。不能读取挂载表时不宣称路径安全。
        actual=$(readlink -f "$current" 2>/dev/null) || { echo UNKNOWN; return; }
        case "$actual" in *[!A-Za-z0-9_./@-]*) echo UNKNOWN; return;; esac
        awk -v target="$actual" '$5==target { mounted=1 } END { if(NR==0)exit 2; if(mounted) exit 3 }' /proc/self/mountinfo 2>/dev/null
        case $? in 0) ;; 3) echo UNSAFE; return;; *) echo UNKNOWN; return;; esac
        accessible "$current" || verified=0
        case "$mode" in "$uid":drwx*|"$uid":drws*) ;; *) writable=0;; esac
    done
    if [ "$verified" != 1 ]; then echo UNKNOWN
    elif [ -d "$current" ] && [ "$writable" != 1 ]; then echo READ_ONLY_DIRECTORY
    elif [ -d "$current" ]; then echo DIRECTORY
    elif [ -f "$current" ]; then echo FILE
    else echo UNSAFE; fi
}
for relative do inspect "$relative"; done
