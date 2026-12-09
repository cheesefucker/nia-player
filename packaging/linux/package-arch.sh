#!/usr/bin/env bash
# Собирает pacman-пакет dist/nia-<версия>-1-x86_64.pkg.tar.zst.
# Нужен Arch (makepkg); бинарники пересобираются на месте.
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
version="$(grep -m1 '^version' "$root/crates/nia-desktop/Cargo.toml" | cut -d'"' -f2)"

cd "$root"
packaging/linux/build.sh

stage="$root/target/linux-stage/nia-$version-linux-x86_64"
work="$root/target/arch-pkg"
rm -rf "$work" && mkdir -p "$work"
cp -r "$stage"/nia "$stage"/nia-server "$stage"/nia.desktop "$stage"/nia-server.service "$stage"/nia-server-enable.sh "$stage"/nia-server.install "$stage"/nia.png "$stage"/slskd "$work/"
if [ -d "$stage/web" ]; then
    cp -r "$stage/web" "$work/web"
fi
cp "$root/packaging/linux/PKGBUILD.release" "$work/PKGBUILD.release"
sed -i "s/^pkgver=.*/pkgver=$version/" "$work/PKGBUILD.release"
cp "$work/PKGBUILD.release" "$work/PKGBUILD"

cd "$work"
makepkg -f --noconfirm
cp "$work"/nia-"$version"-*-x86_64.pkg.tar.zst "$root/dist/"
echo "pacman package: $root/dist/nia-$version-1-x86_64.pkg.tar.zst"