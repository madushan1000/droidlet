# WebView provider prebuilt

`webview.apk` is the standalone AOSP Chromium WebView provider used by the
WebView compatibility work.  It is **not** checked in: the repository's
`.gitignore` excludes `*.apk`, and the file is 261 MB.

| Field | Value |
| --- | --- |
| Package | `com.android.webview` |
| Version | `133.0.6943.137` (`versionCode 694313707`) |
| Source | `system-images;android-36;default;x86_64`, revision `x86_64-36_r02` |
| Download | `https://dl.google.com/android/repository/sys-img/android/x86_64-36_r02.zip` |
| SHA-256 | `0aec4b0b5bad973b60dbbcfb55c1e5826ead6d96a59caa616f391e42e94cdb8d` |
| Native ABI | `x86_64` (contains `lib/x86_64/libwebviewchromium.so`) |

The provider is the default AOSP image rather than the `google_apis` image:
the latter ships Trichrome (`WebViewGoogle` + `TrichromeLibrary`), which is a
different, monolithic packaging.

## Fetching it

```sh
droidlet/tools/fetch_webview_apk.sh
```

The script downloads the system image, extracts the `super`/`product`
partitions and dumps `/app/webview/webview.apk` here.  It needs
`curl`, `unzip`, `debugfs` and `python3`, and about 3 GB of temporary disk.
Use `WEBVIEW_API` / `WEBVIEW_REV` to select another image revision (the
provider must still match the host framework's WebView interfaces closely
enough to load).

`ninja -C builddir install` installs the APK as
`$PREFIX/share/droidlet/webview/webview.apk` when it is present.  The fetch
script touches `prebuilts/meson.build`, so fetching after the build directory
was configured triggers a reconfigure on the next ninja run.

## Running

The provider is opt-in so normal app runs do not pay for parsing a 261 MB APK
and extracting its 143 MB native library:

```sh
DROIDLET_WEBVIEW=1 inst/bin/run_apk.sh --screenshot shot.png droidlet_test_apks/WebViewApp.apk
# or, equivalently:
inst/bin/run_apk.sh --webview --screenshot shot.png droidlet_test_apks/WebViewApp.apk
```

`run_apk.sh` points `DROIDLET_WEBVIEW_APK` at the installed provider.  The host
EGL bridge and hwui share the presenter's Wayland display so Chromium's ANGLE
draw functor can acquire the render thread's native context; no extra
environment variable is needed.

The provider also needs `libwebviewchromium_plat_support`, which is built from
`frameworks/base/native/webview/plat_support` and installed into the host
library directory by the normal build.

## Licensing

The APK contains AOSP/Chromium code and is distributed under its own
licenses; keep the file out of source control and do not redistribute it as
part of droidlet.  See `agent-docs/webview-microg.md` for the compatibility
status.
