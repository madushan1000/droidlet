# libwebviewchromium_plat_support
#
# The WebView provider loads this framework library with
# System.loadLibrary("webviewchromium_plat_support").  It provides the
# draw-fn, GL-functor and graphics-buffer JNI entry points the provider calls
# on the render thread.  droidlet's host hwui already implements the functor
# manager and GLFunctorDrawable, so the AOSP sources build unmodified.

libwebviewchromium_plat_support = shared_library(
  'webviewchromium_plat_support',
  [
    '../../../frameworks/base/native/webview/plat_support/draw_functor.cpp',
    '../../../frameworks/base/native/webview/plat_support/draw_gl_functor.cpp',
    '../../../frameworks/base/native/webview/plat_support/functor_utils.cpp',
    '../../../frameworks/base/native/webview/plat_support/graphics_utils.cpp',
    '../../../frameworks/base/native/webview/plat_support/graphic_buffer_impl.cpp',
    '../../../frameworks/base/native/webview/plat_support/jni_entry_point.cpp',
  ],
  include_directories: [
    '../../../frameworks/base/native/webview/plat_support',
    '../../../frameworks/base/libs/hwui',
    '../../../frameworks/base/libs/hwui/jni',
    '../../../frameworks/native/include',
    '../../../system/core/libsystem/include',
    '../../../frameworks/native/libs/binder/ndk/include_cpp',
    '../../../frameworks/native/libs/binder/ndk/include_ndk',
    '../../../droidlet/host/incfs_stub/include',
    '../../../bionic/libc/kernel/uapi',
    '../../../frameworks/native/libs/math/include',
    frameworks_base_core_jni,
    include_directories('../../../libnativehelper/include_jni'),
    include_directories('../../../system/logging/liblog/include'),
    include_directories('../../../system/core/libutils/include'),
    include_directories('../../../frameworks/native/libs/nativewindow/include'),
    include_directories('../../../frameworks/native/libs/arect/include'),
    include_directories('../../../frameworks/native/libs/nativebase/include'),
    include_directories('../../../frameworks/native/libs/ui/include'),
    include_directories('../../../external/skia/include/utils'),
    include_directories('../../../external/skia/include/core'),
  ],
  cpp_args: [
    '-std=c++20',
    '-D__ANDROID__',
    '-D__INTRODUCED_IN(x)=',
    '-D__ANDROID_API__=26',
    '-D__unused=__attribute__((unused))',
    '-D__RENAME_IF_FILE_OFFSET64(func)=',
    '-DLOG_TAG="webviewchromium_plat_support"',
    '-Wno-unused-parameter',
  ],
  dependencies: [
    libhwui_dep,
    libandroidfw_dep,
    libbase_dep,
    libcutils_dep,
    liblog_dep,
    libnativehelper_dep,
    libui_dep,
    libutils_dep,
    libskia_dep,
    libnativewindow_dep,
    dependency('vulkan'),
  ],
  install: true,
)
