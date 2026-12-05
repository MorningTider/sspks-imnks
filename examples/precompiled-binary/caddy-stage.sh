set -eu

archive=/dependency-cache/caddy_2.11.9_linux_amd64.tar.gz
mkdir app
for member in caddy LICENSE README.md; do
    tar -xOf "$archive" -- "$member" > "app/$member"
    test -s "app/$member"
done
chmod 0755 app/caddy

printf '%s\n' 'Caddy native SPK acceptance' > app/index.html
cat > app/launch.sh <<'SH'
#!/bin/sh
set -eu

site="$SPK_DATA_DIR/site"
mkdir -p "$site"
if [ ! -e "$site/index.html" ]; then
    cp ./app/index.html "$site/index.html"
fi
export XDG_DATA_HOME="$SPK_DATA_DIR/caddy-data"
export XDG_CONFIG_HOME="$SPK_DATA_DIR/caddy-config"
exec ./app/caddy file-server --listen 127.0.0.1:18091 --root "$site"
SH
chmod 0755 app/launch.sh
