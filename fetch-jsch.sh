#!/bin/bash
# Fetch the pinned JSch SSH client jar (mwiede fork, Revised BSD) used by
# the Hermes setup helper. Verified by SHA256; never committed to git.
set -euo pipefail
APP="$(cd "$(dirname "$0")" && pwd)"
VERSION="2.28.9"
SHA256="c474d2eaebc8b7d9ff019d9bec37ede5d8d9a102ceae5fcec39b79cee0402c98"
URL="https://repo1.maven.org/maven2/com/github/mwiede/jsch/${VERSION}/jsch-${VERSION}.jar"
mkdir -p "$APP/libs"
if [ -f "$APP/libs/jsch.jar" ] && echo "$SHA256  $APP/libs/jsch.jar" | sha256sum -c - >/dev/null 2>&1; then
  echo "jsch $VERSION already present (sha256 ok)"
  exit 0
fi
echo "downloading jsch $VERSION"
curl -fsSL --max-time 120 -o "$APP/libs/jsch.jar.tmp" "$URL"
echo "$SHA256  $APP/libs/jsch.jar.tmp" | sha256sum -c -
mv "$APP/libs/jsch.jar.tmp" "$APP/libs/jsch.jar"
ls -lh "$APP/libs/jsch.jar"
