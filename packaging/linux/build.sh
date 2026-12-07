#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
version="$(grep -m1 '^version' "$root/crates/ponos-desktop/Cargo.toml" | cut -d'"' -f2)"
name="ponos-$version-linux-x86_64"
stage="$root/target/linux-stage/$name"

cd "$root"
cargo build --release --locked -p ponos-desktop -p ponos-server
packaging/bundle.sh linux
rm -rf "$stage" && mkdir -p "$stage" "$root/dist"
cp target/release/ponos target/release/ponos-server "$stage/"
cp packaging/linux/install.sh packaging/linux/ponos.desktop packaging/linux/ponos-server.service packaging/linux/ponos-server-enable.sh packaging/linux/ponos-server.install "$stage/"
cp crates/ponos-desktop/assets/icon-512.png "$stage/ponos.png"
cp -r target/bundle/linux/slskd "$stage/slskd"
rm -f "$stage/slskd/.version"
[ -d target/bundle/web ] && cp -r target/bundle/web "$stage/web"
tar -C "$root/target/linux-stage" -czf "$root/dist/$name.tar.gz" "$name"
echo "archive: $root/dist/$name.tar.gz"
