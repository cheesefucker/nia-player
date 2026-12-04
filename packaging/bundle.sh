#!/usr/bin/env bash
set -euo pipefail

target="${1:?usage: bundle.sh linux|windows}"
root="$(cd "$(dirname "$0")/.." && pwd)"
slskd_version="${SLSKD_VERSION:-0.26.2}"
bundle="$root/target/bundle"
case "$target" in
    linux) asset="slskd-$slskd_version-linux-x64.zip" ;;
    windows) asset="slskd-$slskd_version-win-x64.zip" ;;
    *) echo "unknown target: $target"; exit 1 ;;
esac

slskd_dir="$bundle/$target/slskd"
if [ ! -f "$slskd_dir/.version" ] || [ "$(cat "$slskd_dir/.version")" != "$slskd_version" ]; then
    rm -rf "$slskd_dir" && mkdir -p "$slskd_dir"
    curl -fsSL -o "$bundle/$asset" "https://github.com/slskd/slskd/releases/download/$slskd_version/$asset"
    unzip -q -o "$bundle/$asset" -d "$slskd_dir"
    rm -f "$bundle/$asset"
    chmod +x "$slskd_dir/slskd" 2>/dev/null || true
    echo "$slskd_version" > "$slskd_dir/.version"
fi

if [ "${PONOS_SKIP_WEB:-0}" != "1" ] && command -v npm >/dev/null 2>&1; then
    (cd "$root/frontend" && { [ -d node_modules ] || npm ci --silent; } && npm run build --silent)
    rm -rf "$bundle/web" && cp -r "$root/frontend/dist" "$bundle/web"
fi
echo "bundle: $bundle"
