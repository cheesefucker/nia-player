#!/usr/bin/env bash
set -euo pipefail

prefix="${PREFIX:-$HOME/.local}"
here="$(cd "$(dirname "$0")" && pwd)"
autostart=0
uninstall=0
for argument in "$@"; do
    case "$argument" in
        --autostart) autostart=1 ;;
        --uninstall) uninstall=1 ;;
        --prefix=*) prefix="${argument#--prefix=}" ;;
        *) echo "usage: install.sh [--prefix=DIR] [--autostart] [--uninstall]"; exit 1 ;;
    esac
done

bin="$prefix/bin"
library="$prefix/lib/ponos"
applications="$prefix/share/applications"
icons="$prefix/share/icons/hicolor"
autostart_file="${XDG_CONFIG_HOME:-$HOME/.config}/autostart/ponos.desktop"
unit_file="${XDG_CONFIG_HOME:-$HOME/.config}/systemd/user/ponos-server.service"

if [ "$uninstall" = 1 ]; then
    "$bin/ponos" --quit 2>/dev/null || true
    "$bin/ponos" --autostart off >/dev/null 2>&1 || true
    systemctl --user disable --now ponos-server.service >/dev/null 2>&1 || true
    rm -f "$bin/ponos" "$bin/ponos-server" "$applications/ponos.desktop" "$autostart_file" "$unit_file"
    rm -rf "$library"
    for size in 64 128 256 512; do
        rm -f "$icons/${size}x${size}/apps/ponos.png"
    done
    echo "ponos удалён (настройки и база остались в ~/.config/ponos и ~/.local/share/ponos)"
    exit 0
fi

if [ -x "$here/ponos" ]; then
    source_dir="$here"
    binaries="$here"
    assets="$here"
    bundle="$here"
else
    source_dir="$(cd "$here/../.." && pwd)"
    (cd "$source_dir" && cargo build --release --locked -p ponos-desktop -p ponos-server)
    "$source_dir/packaging/bundle.sh" linux
    binaries="$source_dir/target/release"
    assets="$source_dir/packaging/linux"
    bundle="$source_dir/target/bundle"
    [ -d "$bundle/linux/slskd" ] && bundle_slskd="$bundle/linux/slskd"
fi
slskd_source="${bundle_slskd:-$bundle/slskd}"

icon="$assets/ponos.png"
[ -f "$icon" ] || icon="$source_dir/crates/ponos-desktop/assets/icon-512.png"

mkdir -p "$bin" "$applications"
"$bin/ponos" --quit 2>/dev/null && sleep 3 || true
install -m 755 "$binaries/ponos" "$bin/ponos"
install -m 755 "$binaries/ponos-server" "$bin/ponos-server"
rm -rf "$library/slskd" "$library/web"
mkdir -p "$library"
if [ -d "$slskd_source" ]; then
    cp -r "$slskd_source" "$library/slskd"
    rm -f "$library/slskd/.version"
else
    echo "внимание: slskd не найден в пакете — Soulseek работать не будет"
fi
if [ -d "$bundle/web" ]; then
    cp -r "$bundle/web" "$library/web"
fi
sed "s|^Exec=ponos|Exec=$bin/ponos|" "$assets/ponos.desktop" > "$applications/ponos.desktop"
mkdir -p "$(dirname "$unit_file")"
sed "s|%h/.local/bin|$bin|; s|%h/.local/lib/ponos|$library|g" "$assets/ponos-server.service" > "$unit_file"
systemctl --user daemon-reload >/dev/null 2>&1 || true
if systemctl --user enable ponos-server.service >/dev/null 2>&1; then
    echo "сервер включён: запускается при загрузке (без входа в систему: sudo loginctl enable-linger $USER)"
else
    echo "включение сервера не удалось: systemctl --user enable --now ponos-server.service"
fi
for size in 64 128 256 512; do
    mkdir -p "$icons/${size}x${size}/apps"
    if command -v magick >/dev/null 2>&1; then
        magick "$icon" -resize "${size}x${size}" "$icons/${size}x${size}/apps/ponos.png"
    else
        install -m 644 "$icon" "$icons/${size}x${size}/apps/ponos.png"
    fi
done
command -v update-desktop-database >/dev/null 2>&1 && update-desktop-database "$applications" >/dev/null 2>&1 || true
command -v gtk-update-icon-cache >/dev/null 2>&1 && gtk-update-icon-cache -q "$icons" >/dev/null 2>&1 || true

if [ "$autostart" = 1 ]; then
    "$bin/ponos" --autostart on
fi

for tool in ffmpeg yt-dlp; do
    command -v "$tool" >/dev/null 2>&1 || echo "внимание: не найден $tool — установите его пакетным менеджером"
done
command -v deno >/dev/null 2>&1 || echo "совет: установите deno — yt-dlp использует его для YouTube"
echo "ponos установлен в $bin"
