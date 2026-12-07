#!/usr/bin/env bash
# Собирает pacman-пакет dist/ponos-<версия>-1-x86_64.pkg.tar.zst.
# Нужен Arch (makepkg); бинарники пересобираются на месте.
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
version="$(grep -m1 '^version' "$root/crates/ponos-desktop/Cargo.toml" | cut -d'"' -f2)"

cd "$root"
packaging/linux/build.sh

stage="$root/target/linux-stage/ponos-$version-linux-x86_64"
work="$root/target/arch-pkg"
rm -rf "$work" && mkdir -p "$work"
cp -r "$stage"/ponos "$stage"/ponos-server "$stage"/ponos.desktop "$stage"/ponos-server.service "$stage"/ponos-server-enable.sh "$stage"/ponos-server.install "$stage"/ponos.png "$stage"/slskd "$work/"
if [ -d "$stage/web" ]; then
    cp -r "$stage/web" "$work/web"
fi
cp "$root/packaging/linux/PKGBUILD.release" "$work/PKGBUILD.release"
sed -i "s/^pkgver=.*/pkgver=$version/" "$work/PKGBUILD.release"
cp "$work/PKGBUILD.release" "$work/PKGBUILD"

cd "$work"
makepkg -f --noconfirm
cp "$work"/ponos-"$version"-*-x86_64.pkg.tar.zst "$root/dist/"
echo "pacman package: $root/dist/ponos-$version-1-x86_64.pkg.tar.zst"