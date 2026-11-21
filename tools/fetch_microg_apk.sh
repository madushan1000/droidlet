#!/bin/bash
#
# Fetch the microG GmsCore APK used by droidlet's microG compatibility work.
#
# The APK is a large upstream artifact and is not checked in.  This script
# downloads the pinned release, verifies its SHA-256, and installs it as
# prebuilts/microg/gmscore.apk.  The normal build then installs it under
# $PREFIX/share/droidlet/microg/.
#
#   droidlet/tools/fetch_microg_apk.sh
#   MICROG_VERSION=v0.3.18.252432 droidlet/tools/fetch_microg_apk.sh
#
# Requirements: curl, sha256sum.

set -euo pipefail

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$SCRIPT_DIR/.." && pwd)
OUT_DIR="$ROOT/prebuilts/microg"
OUT="$OUT_DIR/gmscore.apk"

VERSION=${MICROG_VERSION:-v0.3.18.252432}
ASSET=${MICROG_ASSET:-com.google.android.gms-252432036.apk}
EXPECTED_SHA256=${MICROG_SHA256:-1094fa60ace2367ac52bd08d1bd4f33fa8144ba930e355121b28234b8ebbf382}
URL="https://github.com/microg/GmsCore/releases/download/$VERSION/$ASSET"

for tool in curl sha256sum; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "error: required tool '$tool' not found" >&2
    exit 1
  fi
done

mkdir -p "$OUT_DIR"
WORK=$(mktemp -d "${TMPDIR:-/tmp}/droidlet-microg-XXXXXX")
trap 'rm -rf "$WORK"' EXIT INT TERM

echo "== downloading $URL"
curl -fL --retry 3 -o "$WORK/$ASSET" "$URL"

echo "== verifying sha256"
actual=$(sha256sum "$WORK/$ASSET" | awk '{print $1}')
if [ "$actual" != "$EXPECTED_SHA256" ]; then
  echo "error: SHA-256 mismatch for $ASSET" >&2
  echo "  expected: $EXPECTED_SHA256" >&2
  echo "  actual:   $actual" >&2
  exit 1
fi

mv "$WORK/$ASSET" "$OUT"
# meson evaluates prebuilts/meson.build at configure time; touch it so the next
# ninja run reconfigures and installs the newly fetched package.
touch "$ROOT/prebuilts/meson.build"
echo "== installed $OUT"
echo "   package: com.google.android.gms ($VERSION)"
