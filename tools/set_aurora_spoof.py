#!/usr/bin/env python3
"""
Configure Aurora Store's device-spoof setting for droidlet.

Google Play identifies a client by the device properties it sends during
checkin/auth.  droidlet's native Build identity ("droidlet", SDK 37, x86_64)
is not a Play-certified device, so the fdfe/details response can contain no
installable package: Aurora shows "v (0)" and a zero-byte size.

Aurora ships valid Play profiles; the helper defaults to the Pixel 9a
profile because Play only returns downloadable packages for a certified
phone device.  It writes that profile into Aurora's SharedPreferences and
clears the cached auth/HTTP/database state so the next launch performs an
anonymous login as that device.

Usage:
    python3 droidlet/tools/set_aurora_spoof.py
    ANDROID_DATA=/path/to/android-data python3 ... [--package com.aurora.store]

Then launch Aurora, choose Anonymous if asked, and open an app page.
"""

import argparse
import json
import os
import shutil
import sys
import xml.etree.ElementTree as ET

AUTH_KEYS = {
    "PREFERENCE_AUTH_DATA",
    "ACCOUNT_AUTH_PLAIN",
    "ACCOUNT_EMAIL_PLAIN",
    "ACCOUNT_SIGNED_IN",
    "ACCOUNT_TYPE",
    "PREFERENCE_AUTH_VIA_MICROG",
}


def load_properties(path):
    properties = {}
    with open(path, encoding="utf-8") as stream:
        for line in stream:
            line = line.rstrip("\n")
            if not line or line.lstrip().startswith("#") or "=" not in line:
                continue
            key, value = line.split("=", 1)
            properties[key] = value
    return properties


def set_value(root, name, kind, value):
    for element in list(root):
        if element.get("name") == name:
            root.remove(element)
    element = ET.SubElement(root, kind)
    element.set("name", name)
    if kind == "boolean":
        element.set("value", "true" if value else "false")
    else:
        element.text = value


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--package", default="com.aurora.store")
    parser.add_argument("--profile",
                        default=os.path.join(os.path.dirname(__file__),
                                             "aurora-device.properties"))
    parser.add_argument("--keep-auth", action="store_true",
                        help="do not remove the stored anonymous session")
    args = parser.parse_args()

    android_data = os.environ.get("ANDROID_DATA")
    if not android_data:
        here = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
        android_data = os.path.join(here, "..", "android-data")
    app_data = os.path.join(android_data, "data", args.package)
    prefs_path = os.path.join(app_data, "shared_prefs",
                              f"{args.package}_preferences.xml")
    if not os.path.isdir(app_data):
        print(f"error: {app_data} does not exist; run {args.package} once first",
              file=sys.stderr)
        return 1

    properties = load_properties(args.profile)
    if not properties:
        print(f"error: no properties in {args.profile}", file=sys.stderr)
        return 1

    os.makedirs(os.path.dirname(prefs_path), exist_ok=True)
    if os.path.exists(prefs_path):
        tree = ET.parse(prefs_path)
        root = tree.getroot()
    else:
        root = ET.Element("map")
        tree = ET.ElementTree(root)

    if not args.keep_auth:
        for element in list(root):
            if element.get("name") in AUTH_KEYS:
                root.remove(element)
    set_value(root, "DEVICE_SPOOF_ENABLED", "boolean", True)
    set_value(root, "DEVICE_SPOOF_PROPERTIES", "string",
              json.dumps(properties, separators=(",", ":")))
    tree.write(prefs_path, encoding="utf-8", xml_declaration=True)

    # Drop stale cached details and the app database; both can still contain
    # the zero-version/zero-size response from the old device identity.
    for relative in ("cache/http_cache_v2", "cache/Downloads", "databases"):
        target = os.path.join(app_data, relative)
        if os.path.isdir(target):
            shutil.rmtree(target, ignore_errors=True)
    for name in ("androidx.work.workdb", "androidx.work.workdb-shm",
                 "androidx.work.workdb-wal"):
        target = os.path.join(app_data, "no_backup", name)
        if os.path.exists(target):
            os.remove(target)

    print(f"== configured {args.package} device spoof: "
          f"{properties.get('UserReadableName', 'unknown')}")
    print(f"   profile: {args.profile}")
    if not args.keep_auth:
        print("   cleared the stored anonymous session")
    print("   relaunch Aurora and choose Anonymous if prompted")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
