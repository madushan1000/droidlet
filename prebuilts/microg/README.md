# microG GmsCore prebuilt

`gmscore.apk` is the upstream microG GmsCore package used by droidlet's
Google Play services compatibility work.  It is **not** checked in: the
repository's `.gitignore` excludes `*.apk`, and the file is about 104 MB.

| Field | Value |
| --- | --- |
| Package | `com.google.android.gms` |
| Version | `0.3.18.252432` (`versionCode 252432036`) |
| Release | `v0.3.18.252432` |
| Download | `https://github.com/microg/GmsCore/releases/download/v0.3.18.252432/com.google.android.gms-252432036.apk` |
| SHA-256 | `1094fa60ace2367ac52bd08d1bd4f33fa8144ba930e355121b28234b8ebbf382` |
| Signing certificate SHA-256 | `9bd06727e62796c0130eb6dab39b73157451582cbd138e86c468acc395d14165` |
| Native ABI | `x86_64` (cronet, conscrypt, mapbox, opencv, libc++_shared) |

The release also publishes `org.microg.gms-...-user.apk` and `-hw` variants.
droidlet uses the standard `com.google.android.gms` build; the package name is
what apps and the framework resolve.

## Fetching it

```sh
droidlet/tools/fetch_microg_apk.sh
```

The script downloads the pinned GitHub release and verifies its SHA-256.  Use
`MICROG_VERSION` / `MICROG_ASSET` / `MICROG_SHA256` to select another release.

`ninja -C builddir install` installs the APK as
`$PREFIX/share/droidlet/microg/gmscore.apk` when it is present.

## Running

The package is opt-in so ordinary app runs do not parse and extract a 104 MB
APK:

```sh
inst/bin/run_apk.sh --microg droidlet_test_apks/GmsProbeApp.apk
```

`run_apk.sh` points `DROIDLET_MICROG_APK` at the installed package.  It also
enables the bundled WebView provider, because microG's Google account/login
flow constructs a `WebView`; use `--no-webview` to keep it disabled.  An app
can also use `DROIDLET_EXTRA_APKS` / `DROIDLET_MICROG_APK` directly.

## Signature spoofing

microG is signed by the NOGAPPS project, not Google.  Apps that only check
package availability and version work without any spoofing.  Apps that compare
the package certificate need an explicit compatibility mapping:

```sh
DROIDLET_SIGNATURE_SPOOF="com.google.android.gms=/path/to/google-play-services.der" \
    inst/bin/run_apk.sh --microg droidlet_test_apks/GmsProbeApp.apk
```

or:

```sh
inst/bin/run_apk.sh --spoof-signature com.google.android.gms=/path/to/cert.der \
    --microg droidlet_test_apks/GmsProbeApp.apk
```

The mapping replaces `PackageInfo.signatures` for the named package.  It is a
compatibility mechanism, not a security boundary; it is off by default.

## Licensing

microG GmsCore is distributed under its own license (GPLv3 for the project).
Keep the APK out of source control and do not redistribute it as part of
droidlet.  See `agent-docs/webview-microg.md` for the compatibility status.
