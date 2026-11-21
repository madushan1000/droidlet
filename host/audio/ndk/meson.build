# Host NDK audio stub library.
#
# Chromium's WebView links libaaudio.so directly.  The host has no audio HAL,
# so the stub keeps every symbol resolvable and reports unavailable on open.

libaaudio = shared_library(
  'aaudio',
  'aaudio_stub.cpp',
  include_directories: [
    include_directories('../../../../frameworks/av/media/libaaudio/include'),
  ],
  cpp_args: [
    '-std=c++20',
    '-D__INTRODUCED_IN(x)=',
    '-D_Nonnull=',
    '-D_Nullable=',
  ],
  install: true,
)
