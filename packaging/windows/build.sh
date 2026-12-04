#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
version="$(grep -m1 '^version' "$root/crates/ponos-desktop/Cargo.toml" | cut -d'"' -f2)"
stage="$root/target/windows-stage"
dist="$root/dist"
tools="$root/target/windows-tools"

if [ "${PONOS_IN_CONTAINER:-0}" != "1" ]; then
    "$root/packaging/bundle.sh" windows
    docker build -t ponos-windows-build "$root/packaging/windows"
    exec docker run --rm \
        --user "$(id -u):$(id -g)" \
        -e PONOS_IN_CONTAINER=1 \
        -e CARGO_HOME=/src/target/windows-cargo \
        -v "$root:/src" \
        ponos-windows-build /src/packaging/windows/build.sh
fi

cargo build --release --locked --target x86_64-pc-windows-gnu -p ponos-desktop -p ponos-server

mkdir -p "$tools" "$stage" "$dist"
if [ ! -f "$tools/ffmpeg.exe" ]; then
    curl -fsSL -o "$tools/ffmpeg.zip" https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-win64-gpl.zip
    unzip -j -o "$tools/ffmpeg.zip" '*/bin/ffmpeg.exe' -d "$tools"
    rm "$tools/ffmpeg.zip"
fi
if [ ! -f "$tools/yt-dlp.exe" ]; then
    curl -fsSL -o "$tools/yt-dlp.exe" https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp.exe
fi
if [ ! -f "$tools/deno.exe" ]; then
    curl -fsSL -o "$tools/deno.zip" https://github.com/denoland/deno/releases/latest/download/deno-x86_64-pc-windows-msvc.zip
    unzip -o "$tools/deno.zip" deno.exe -d "$tools"
    rm "$tools/deno.zip"
fi

rm -rf "$stage" && mkdir -p "$stage"
cp "$root/target/x86_64-pc-windows-gnu/release/ponos.exe" "$stage/"
cp "$root/target/x86_64-pc-windows-gnu/release/ponos-server.exe" "$stage/"
cp "$tools/ffmpeg.exe" "$tools/yt-dlp.exe" "$tools/deno.exe" "$stage/"
cp "$root/crates/ponos-desktop/assets/ponos.ico" "$stage/"
mkdir -p "$stage/slskd"
cp -r "$root/target/bundle/windows/slskd/." "$stage/slskd/"
rm -f "$stage/slskd/.version"
if [ -d "$root/target/bundle/web" ]; then
    cp -r "$root/target/bundle/web" "$stage/web"
else
    mkdir -p "$stage/web"
fi

makensis -V2 -DVERSION="$version" -DSTAGE="$stage" -DOUTPUT="$dist/ponos-setup-$version.exe" "$root/packaging/windows/ponos.nsi"
echo "installer: $dist/ponos-setup-$version.exe"
