#!/bin/bash

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
cd "$SCRIPT_DIR" || exit 1

PATH=${PATH}:${SCRIPT_DIR}

# Friendly shorthands for opt-in auxiliary packages.
launcher_args=()
spoof_args=()
while [ $# -gt 0 ]; do
    case "$1" in
        --webview)
            DROIDLET_WEBVIEW=1
            ;;
        --microg)
            DROIDLET_MICROG=1
            ;;
        --spoof-signature)
            shift
            if [ $# -eq 0 ]; then
                echo "error: --spoof-signature needs package=path" >&2
                exit 2
            fi
            spoof_args+=("$1")
            ;;
        --spoof-signature=*)
            spoof_args+=("${1#*=}")
            ;;
        *)
            launcher_args+=("$1")
            ;;
    esac
    shift
done
set -- "${launcher_args[@]}"
if [ ${#spoof_args[@]} -gt 0 ]; then
    DROIDLET_SIGNATURE_SPOOF=$(IFS=:; echo "${spoof_args[*]}")
fi

export PREFIX=${SCRIPT_DIR}/..
export ANDROID_DATA=${PREFIX}/android-data
export LD_LIBRARY_PATH=${PREFIX}/lib/x86_64-linux-gnu
# Choreographer's vsync path needs the SurfaceFlinger scheduler, which the
# in-process composer does not implement.  Use its timer-based frame
# scheduling instead so that ViewRootImpl runs traversals.
export HOST_PROPERTIES="ro.product.cpu.abilist64=x86_64;ro.dalvik.vm.native.bridge=0;ro.build.version.sdk_full=37.0;debug.choreographer.vsync=false"
export ANDROID_ROOT=${PREFIX}
export ANDROID_ART_ROOT=${PREFIX}
export ANDROID_I18N_ROOT=${PREFIX}
export ANDROID_TZDATA_ROOT=${PREFIX}
export BOOTCLASSPATH=${PREFIX}/framework/framework-overlay-hostdex.jar:${PREFIX}/framework/framework-hostdex.jar:${PREFIX}/framework/core-oj-hostdex.jar:${PREFIX}/framework/core-libart-hostdex.jar:${PREFIX}/framework/icu4j-hostdex.jar:${PREFIX}/framework/okhttp-hostdex.jar:${PREFIX}/framework/apache_xml-hostdex.jar:${PREFIX}/framework/bouncycastle-hostdex.jar:${PREFIX}/framework/conscrypt-hostdex.jar
# Optional bundled WebView provider.  Opt in with DROIDLET_WEBVIEW=1 so
# ordinary app runs do not parse and extract the large provider package.
if [ "${DROIDLET_WEBVIEW:-0}" = "1" ]; then
    if [ -z "${DROIDLET_WEBVIEW_APK:-}" ] && \
            [ -f "${PREFIX}/share/droidlet/webview/webview.apk" ]; then
        export DROIDLET_WEBVIEW_APK=${PREFIX}/share/droidlet/webview/webview.apk
    fi
fi
if [ "${DROIDLET_MICROG:-0}" = "1" ]; then
    if [ -z "${DROIDLET_MICROG_APK:-}" ] && \
            [ -f "${PREFIX}/share/droidlet/microg/gmscore.apk" ]; then
        export DROIDLET_MICROG_APK=${PREFIX}/share/droidlet/microg/gmscore.apk
    fi
fi
export DROIDLET_SIGNATURE_SPOOF=${DROIDLET_SIGNATURE_SPOOF:-}

# --dpi 240 --size 600x1024 \

mkdir -p ${ANDROID_DATA}/dalvik-cache/x86_64

droidlet \
    -verbose:class \
    "$@" \
