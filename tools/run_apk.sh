#!/bin/bash

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
INVOCATION_DIR=$PWD
# Keep the caller's working directory so relative APK, screenshot, data and
# input paths resolve where the command was typed.  The launcher binary is
# found through PATH instead.
export PATH="${SCRIPT_DIR}:${PATH}"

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
            # microG's Google account flow creates a WebView.  Prefer the
            # bundled provider so Aurora's Google button does not kill the
            # process; DROIDLET_WEBVIEW=0 keeps it opt-out.
            if [ "${DROIDLET_WEBVIEW:-}" != "0" ]; then
                DROIDLET_WEBVIEW=1
            fi
            ;;
        --no-webview)
            DROIDLET_WEBVIEW=0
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
# Resolve the app argument.  A *.apk argument is tried as an APK path first,
# then as an installed package id.  Any other argument is an installed package
# id resolved under $ANDROID_DATA/app/<id>/base.apk.
PREFIX=$(cd "${SCRIPT_DIR}/.." && pwd)
ANDROID_DATA=${PREFIX}/android-data
app_index=-1
for i in "${!launcher_args[@]}"; do
    case "${launcher_args[$i]}" in
        *.apk)
            app_index=$i
            break
            ;;
    esac
done
if [ "$app_index" -lt 0 ]; then
    # No .apk argument: find the last non-option argument that resolves to an
    # installed package.
    for ((i=${#launcher_args[@]}-1; i>=0; i--)); do
        candidate=${launcher_args[$i]}
        case "$candidate" in
            ""|-*) continue ;;
        esac
        if [ -f "$ANDROID_DATA/app/$candidate/base.apk" ]; then
            app_index=$i
            break
        fi
    done
    if [ "$app_index" -lt 0 ]; then
        echo "error: no APK or installed package found in arguments" >&2
        exit 2
    fi
fi
app_arg=${launcher_args[$app_index]}
case "$app_arg" in
    *.apk)
        resolve_apk() {
            local candidate=$1
            printf '%s/%s\n' \
                "$(cd "$2" && cd "$(dirname "$candidate")" 2>/dev/null && pwd)" \
                "$(basename "$candidate")"
        }
        resolved=
        if [ -f "$app_arg" ]; then
            resolved=$(resolve_apk "$app_arg" "$INVOCATION_DIR")
        elif [ -f "$INVOCATION_DIR/$app_arg" ]; then
            resolved=$(resolve_apk "$app_arg" "$INVOCATION_DIR")
        elif [ -f "$SCRIPT_DIR/$app_arg" ]; then
            resolved=$(resolve_apk "$app_arg" "$SCRIPT_DIR")
        else
            # Be forgiving about a leading ../ that overshoots the checkout
            # (the historical wrapper ran from inst/bin).
            stripped=$app_arg
            while [[ "$stripped" == ../* ]]; do
                stripped=${stripped#../}
                if [ -f "$INVOCATION_DIR/$stripped" ]; then
                    resolved=$(resolve_apk "$stripped" "$INVOCATION_DIR")
                    break
                fi
                if [ -f "$SCRIPT_DIR/../../$stripped" ]; then
                    resolved=$(resolve_apk "$stripped" "$SCRIPT_DIR/../..")
                    break
                fi
            done
        fi
        if [ -n "$resolved" ] && [ -f "$resolved" ]; then
            launcher_args[$app_index]=$resolved
        else
            case "$app_arg" in
                */*|..*|"")
                    package_path=
                    ;;
                *)
                    package_path="$ANDROID_DATA/app/$app_arg/base.apk"
                    ;;
            esac
            if [ -n "$package_path" ] && [ -f "$package_path" ]; then
                launcher_args[$app_index]=$package_path
            else
                echo "error: APK not found and package not installed: $app_arg" >&2
                echo "  tried: $INVOCATION_DIR/$app_arg" >&2
                echo "  tried: $SCRIPT_DIR/$app_arg" >&2
                exit 2
            fi
        fi
        ;;
    *)
        case "$app_arg" in
            */*|..*|"")
                echo "error: invalid package id: $app_arg" >&2
                exit 2
                ;;
        esac
        package_path="$ANDROID_DATA/app/$app_arg/base.apk"
        if [ ! -f "$package_path" ]; then
            echo "error: package not installed: $app_arg" >&2
            echo "  tried: $package_path" >&2
            exit 2
        fi
        launcher_args[$app_index]=$package_path
        ;;
esac
set -- "${launcher_args[@]}"
if [ ${#spoof_args[@]} -gt 0 ]; then
    DROIDLET_SIGNATURE_SPOOF=$(IFS=:; echo "${spoof_args[*]}")
fi

PREFIX=$(cd "${SCRIPT_DIR}/.." && pwd)
export PREFIX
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
