#!/usr/bin/env bash
# Автонастройка headless-сервера ponos для указанного пользователя:
# включает systemd user-юнит, разрешает запуск без входа (linger) и
# поднимает сервер, если пользовательский менеджер уже работает.
# Вызывается post-install скриптами deb/pacman; без аргумента пользователь
# определяется из SUDO_USER/logname. Аргумент: имя пользователя (опционально).
set -u

user="${1:-}"
if [ -z "$user" ]; then
    user="${SUDO_USER:-}"
    if [ -z "$user" ] && command -v logname >/dev/null 2>&1; then
        user="$(logname 2>/dev/null || true)"
    fi
fi
if [ -z "$user" ] || [ "$user" = root ]; then
    echo "ponos: пользователь не определён — сервер не включён" >&2
    echo "включите вручную: systemctl --user enable --now ponos-server.service && sudo loginctl enable-linger \$USER" >&2
    exit 0
fi

home="$(getent passwd "$user" 2>/dev/null | cut -d: -f6)"
if [ -z "$home" ] || [ ! -d "$home" ]; then
    echo "ponos: домашний каталог пользователя $user не найден — пропуск" >&2
    exit 0
fi

unit_file=/usr/lib/systemd/user/ponos-server.service
if [ ! -f "$unit_file" ]; then
    echo "ponos: юнит $unit_file не найден — пропуск" >&2
    exit 0
fi
if grep -q '%h/.local' "$unit_file"; then
    sed -i 's|%h/.local/bin/ponos-server|/usr/bin/ponos-server|; s|%h/.local/lib/ponos|/usr/lib/ponos|;' "$unit_file"
fi

unit_dir="$home/.config/systemd/user"
wants_dir="$unit_dir/default.target.wants"
mkdir -p "$wants_dir"
ln -sfn "$unit_file" "$wants_dir/ponos-server.service"

if [ "$(id -u)" = 0 ] && [ "$(loginctl show-user "$user" -p Linger --value 2>/dev/null)" != "yes" ]; then
    loginctl enable-linger "$user" || echo "ponos: не удалось включить linger для $user" >&2
fi

uid="$(id -u "$user" 2>/dev/null)" || exit 0
runtime_dir="/run/user/$uid"
if [ -d "$runtime_dir" ]; then
    runner=(runuser -u "$user" --)
    if [ "$(id -u)" != 0 ]; then
        runner=(sudo -u "$user")
    fi
    "${runner[@]}" env XDG_RUNTIME_DIR="$runtime_dir" DBUS_SESSION_BUS_ADDRESS="unix:path=$runtime_dir/bus" \
        systemctl --user daemon-reload >/dev/null 2>&1 || true
    "${runner[@]}" env XDG_RUNTIME_DIR="$runtime_dir" DBUS_SESSION_BUS_ADDRESS="unix:path=$runtime_dir/bus" \
        systemctl --user start ponos-server.service >/dev/null 2>&1 || true
fi

echo "ponos: сервер включён для $user (запуск при загрузке без входа в систему)"