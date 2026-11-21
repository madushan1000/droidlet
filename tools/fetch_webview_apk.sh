#!/bin/bash
#
# Fetch the standalone AOSP Chromium WebView provider used by droidlet's
# WebView compatibility work.
#
# The provider lives in an emulator system image.  This script downloads the
# image, finds the "super" partition, extracts the dynamic partitions that can
# contain WebView, and dumps /app/webview/webview.apk into prebuilts/webview/.
#
#   droidlet/tools/fetch_webview_apk.sh
#   WEBVIEW_API=36 WEBVIEW_REV=r02 droidlet/tools/fetch_webview_apk.sh
#
# Requirements: curl, unzip, debugfs, python3, ~4 GB temporary disk.

set -euo pipefail

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$SCRIPT_DIR/.." && pwd)
OUT_DIR="$ROOT/prebuilts/webview"
OUT="$OUT_DIR/webview.apk"

API=${WEBVIEW_API:-36}
REV=${WEBVIEW_REV:-r02}
ZIP_NAME="x86_64-${API}_${REV}.zip"
URL="https://dl.google.com/android/repository/sys-img/android/$ZIP_NAME"
EXPECTED_SHA256=${WEBVIEW_SHA256:-0aec4b0b5bad973b60dbbcfb55c1e5826ead6d96a59caa616f391e42e94cdb8d}

for tool in curl unzip debugfs python3; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "error: required tool '$tool' not found" >&2
    exit 1
  fi
done

mkdir -p "$OUT_DIR"
WORK=$(mktemp -d "${TMPDIR:-/tmp}/droidlet-webview-XXXXXX")
trap 'rm -rf "$WORK"' EXIT INT TERM

echo "== downloading $URL"
curl -fL --retry 3 -o "$WORK/$ZIP_NAME" "$URL"

echo "== extracting system.img"
unzip -o -q "$WORK/$ZIP_NAME" "x86_64/system.img" -d "$WORK/aosp"
SYSIMG="$WORK/aosp/x86_64/system.img"
if [ ! -f "$SYSIMG" ]; then
  echo "error: $ZIP_NAME did not contain x86_64/system.img" >&2
  exit 1
fi

echo "== extracting dynamic partitions"
python3 - "$SYSIMG" "$WORK/partitions" <<'PY'
import os
import struct
import sys

image, out_dir = sys.argv[1], sys.argv[2]
os.makedirs(out_dir, exist_ok=True)
f = open(image, "rb")


def read_at(offset, count):
    f.seek(offset)
    data = f.read(count)
    if len(data) != count:
        raise SystemExit("short read at 0x%x" % offset)
    return data


# Locate the "super" partition in the GPT.
gpt = read_at(512, 92)
if gpt[:8] != b"EFI PART":
    raise SystemExit("no GPT header in system.img")
entry_lba = struct.unpack("<Q", gpt[72:80])[0]
entry_count = struct.unpack("<I", gpt[80:84])[0]
entry_size = struct.unpack("<I", gpt[84:88])[0]
super_lba = None
for i in range(entry_count):
    entry = read_at(entry_lba * 512 + i * entry_size, entry_size)
    if entry[:16] == b"\0" * 16:
        continue
    name = entry[56:128].decode("utf-16-le", errors="replace").rstrip("\0")
    if name == "super":
        super_lba = struct.unpack("<Q", entry[32:40])[0]
        break
if super_lba is None:
    raise SystemExit("no 'super' partition in system.img")

super_offset = super_lba * 512

# liblp geometry: two geometry copies follow the reserved 4 KiB, then the
# primary metadata slots.
geometry = read_at(super_offset + 4096, 52)
magic, struct_size, _checksum, max_size, slot_count, _block_size = \
    struct.unpack("<II32sIII", geometry)
if magic != 0x616C4467:
    raise SystemExit("bad liblp geometry magic")
if struct_size < 52:
    raise SystemExit("unsupported liblp geometry size %d" % struct_size)

metadata_offset = super_offset + 4096 + 4096 * 2
header = read_at(metadata_offset, 144)
magic, major, minor, header_size = struct.unpack("<IHHI", header[:12])
if magic != 0x414C5030:
    raise SystemExit("bad liblp metadata header magic")
if header_size < 128:
    raise SystemExit("unsupported liblp header size %d" % header_size)

# v1.0 uses 12-byte table descriptors; later revisions use 16.
stride = 12 if header_size == 128 else 16
if 80 + 4 * stride > header_size:
    raise SystemExit("metadata header too small for descriptors")


def descriptor(index):
    base = 80 + index * stride
    offset, count, entry_size = struct.unpack("<III", header[base:base + 12])
    return offset, count, entry_size


part_desc = descriptor(0)
extent_desc = descriptor(1)
tables = metadata_offset + header_size


def table(desc):
    offset, count, entry_size = desc
    return [read_at(tables + offset + i * entry_size, entry_size)
            for i in range(count)]


partitions = []
for entry in table(part_desc):
    name = entry[:36].decode("utf-8", errors="replace").rstrip("\0")
    _attrs, first_extent, num_extents, _group = struct.unpack("<IIII", entry[36:52])
    partitions.append((name, first_extent, num_extents))

extents = []
for entry in table(extent_desc):
    num_sectors, target_type, target_data, _target_source = \
        struct.unpack("<QIQI", entry[:24])
    extents.append((num_sectors, target_type, target_data))

# Extract the partitions that can carry WebView.  The emulator image puts it
# in "product"; keep the others as fallbacks for other image revisions.
want = {"product", "system", "system_ext"}
for name, first_extent, num_extents in partitions:
    if name not in want:
        continue
    out_path = os.path.join(out_dir, name + ".img")
    written = 0
    with open(out_path, "wb") as out:
        for index in range(first_extent, first_extent + num_extents):
            num_sectors, target_type, target_data = extents[index]
            if target_type != 0:
                raise SystemExit("non-linear extent in partition %s" % name)
            remaining = num_sectors * 512
            f.seek(super_offset + target_data * 512)
            while remaining:
                chunk = f.read(min(8 * 1024 * 1024, remaining))
                if not chunk:
                    raise SystemExit("short extent in partition %s" % name)
                out.write(chunk)
                remaining -= len(chunk)
                written += len(chunk)
    print("  %s -> %s (%d bytes)" % (name, out_path, written))
PY

found=
for part in product system system_ext; do
  img="$WORK/partitions/$part.img"
  [ -f "$img" ] || continue
  if debugfs -R "ls /app/webview" "$img" >/dev/null 2>&1; then
    echo "== dumping WebView provider from $part"
    rm -f "$OUT"
    debugfs -R "dump /app/webview/webview.apk $OUT" "$img" >/dev/null 2>&1 || true
    if [ -s "$OUT" ]; then
      found="$part"
      break
    fi
  fi
done

if [ -z "$found" ]; then
  echo "error: /app/webview/webview.apk not found in the image" >&2
  exit 1
fi

if [ -n "$EXPECTED_SHA256" ]; then
  actual=$(sha256sum "$OUT" | cut -d' ' -f1)
  if [ "$actual" != "$EXPECTED_SHA256" ]; then
    echo "warning: sha256 mismatch for $OUT" >&2
    echo "  expected $EXPECTED_SHA256" >&2
    echo "  actual   $actual" >&2
    echo "  (set WEBVIEW_SHA256= to accept another image revision)" >&2
    rm -f "$OUT"
    exit 1
  fi
fi

ls -lh "$OUT"

# Meson decides whether to install the provider at configure time.  Touching
# the fragment forces a reconfigure on the next ninja invocation when the APK
# was fetched after the build directory was created.
touch "$ROOT/prebuilts/meson.build"

echo "WebView provider installed at $OUT"
echo "run 'ninja -C builddir install' to install it into share/droidlet/webview"
