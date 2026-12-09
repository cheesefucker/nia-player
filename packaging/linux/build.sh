#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
version="$(grep -m1 '^version' "$root/crates/nia-desktop/Cargo.toml" | cut -d'"' -f2)"
name="nia-$version-linux-x86_64"
stage="$root/target/linux-stage/$name"

cd "$root"
cargo build --release --locked -p nia-desktop -p nia-server
packaging/bundle.sh linux
rm -rf "$stage" && mkdir -p "$stage" "$root/dist"
cp target/release/nia target/release/nia-server "$stage/"
cp packaging/linux/install.sh packaging/linux/nia.desktop packaging/linux/nia-server.service packaging/linux/nia-server-enable.sh packaging/linux/nia-server.install "$stage/"
cp crates/nia-desktop/assets/icon-512.png "$stage/nia.png"
cp -r target/bundle/linux/slskd "$stage/slskd"
rm -f "$stage/slskd/.version"
[ -d target/bundle/web ] && cp -r target/bundle/web "$stage/web"
tar -C "$root/target/linux-stage" -czf "$root/dist/$name.tar.gz" "$name"
echo "archive: $root/dist/$name.tar.gz"
