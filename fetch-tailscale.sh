#!/bin/bash
# Downloads the pinned official Tailscale arm64 static binaries and installs
# them as jniLibs/*.so (Android only extracts/executes native libs from there).
set -euo pipefail
TS_VERSION="${TS_VERSION:-1.106.6}"
TS_SHA256="${TS_SHA256:-76acc25127c51ea02241030e996e986144d8b9e1097140bba84bd37853ed0c28}"
APP="$(cd "$(dirname "$0")" && pwd)"
URL="https://pkgs.tailscale.com/stable/tailscale_${TS_VERSION}_arm64.tgz"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
echo "Downloading $URL"
curl -fL "$URL" -o "$TMP/ts.tgz"
echo "$TS_SHA256  $TMP/ts.tgz" | sha256sum -c -
tar xzf "$TMP/ts.tgz" -C "$TMP"
mkdir -p "$APP/jniLibs/arm64-v8a"
cp "$TMP/tailscale_${TS_VERSION}_arm64/tailscaled" "$APP/jniLibs/arm64-v8a/libtailscaled.so"
cp "$TMP/tailscale_${TS_VERSION}_arm64/tailscale"  "$APP/jniLibs/arm64-v8a/libtailscale-cli.so"
chmod +x "$APP/jniLibs/arm64-v8a/"*.so
echo "Tailscale $TS_VERSION installed into jniLibs/arm64-v8a/"
