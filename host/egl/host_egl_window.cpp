/*
 * Host EGL window-surface bridge.
 *
 * Android EGL creates window surfaces from ANativeWindow.  Desktop Mesa
 * expects a Wayland wl_egl_window (or X11/GBM) instead.  For the host build we
 * create a small offscreen Wayland surface for each Android window and copy
 * the rendered frame into the Android window buffer in eglSwapBuffers().
 */

#define LOG_TAG "droidlet-egl"

#include "host_egl_window.h"
#include "wayland_host.h"

#include <android/hardware_buffer.h>
#include <android/native_window.h>
#include <android/rect.h>
#include <EGL/eglext.h>
#include <GLES2/gl2.h>
#include <vndk/hardware_buffer.h>
#include <wayland-client.h>
#include <wayland-egl.h>

#include <algorithm>
#include <atomic>
#include <cerrno>
#include <chrono>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <sys/syscall.h>
#include <thread>
#include <unordered_map>
#include <unistd.h>
#include <vector>

#include <log/log.h>


namespace android {
namespace {

constexpr int kWindowFormatBgra8888 = 5;  // AHARDWAREBUFFER_FORMAT_B8G8R8A8_UNORM
constexpr int kWindowFormatRgb565 = 4;    // AHARDWAREBUFFER_FORMAT_R5G6B5_UNORM

long threadId() {
    return static_cast<long>(syscall(SYS_gettid));
}

// Android's eglGetNativeClientBufferANDROID is a thin wrapper around the
// underlying AHardwareBuffer, and eglCreateImageKHR(EGL_NATIVE_BUFFER_ANDROID)
// turns it into an EGLImage.  Desktop Mesa has neither, but it does support
// EGL_EXT_image_dma_buf_import, so import the host buffer's dma-buf directly.
constexpr EGLint kDrmFormatAbgr8888 = 0x34324241;  // 'AB24'
constexpr EGLint kDrmFormatXbgr8888 = 0x34324258;  // 'XB24'
constexpr EGLint kDrmFormatArgb8888 = 0x34325241;  // 'AR24'
constexpr EGLint kDrmFormatRgb565 = 0x36314752;    // 'RG16'

uint32_t hardwareBufferFormatForSizes(EGLint red, EGLint green, EGLint blue, EGLint alpha) {
    if (red == 8 && green == 8 && blue == 8 && alpha == 8) {
        return AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM;
    }
    if (red == 8 && green == 8 && blue == 8 && alpha == 0) {
        return AHARDWAREBUFFER_FORMAT_R8G8B8X8_UNORM;
    }
    if (red == 5 && green == 6 && blue == 5 && alpha == 0) {
        return AHARDWAREBUFFER_FORMAT_R5G6B5_UNORM;
    }
    return 0;
}

uint32_t hardwareBufferFormatForDrmFormat(EGLint fourcc) {
    switch (fourcc) {
        case kDrmFormatAbgr8888:
            return AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM;
        case kDrmFormatXbgr8888:
            return AHARDWAREBUFFER_FORMAT_R8G8B8X8_UNORM;
        case kDrmFormatArgb8888:
            return AHARDWAREBUFFER_FORMAT_B8G8R8A8_UNORM;
        case kDrmFormatRgb565:
            return AHARDWAREBUFFER_FORMAT_R5G6B5_UNORM;
        default:
            return 0;
    }
}

EGLint drmFormatForHardwareBuffer(uint32_t format, uint32_t* bytesPerPixel) {
    switch (format) {
        case AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM:
            *bytesPerPixel = 4;
            return kDrmFormatAbgr8888;
        case AHARDWAREBUFFER_FORMAT_R8G8B8X8_UNORM:
            *bytesPerPixel = 4;
            return kDrmFormatXbgr8888;
        case AHARDWAREBUFFER_FORMAT_B8G8R8A8_UNORM:
            *bytesPerPixel = 4;
            return kDrmFormatArgb8888;
        case AHARDWAREBUFFER_FORMAT_R5G6B5_UNORM:
            *bytesPerPixel = 2;
            return kDrmFormatRgb565;
        default:
            return 0;
    }
}

EGLImage importHardwareBufferAsEGLImage(EGLDisplay display,
                                       const AHardwareBuffer* buffer) {
    if (buffer == nullptr) {
        return EGL_NO_IMAGE;
    }

    AHardwareBuffer_Desc desc = {};
    AHardwareBuffer_describe(buffer, &desc);
    uint32_t bytesPerPixel = 0;
    const EGLint fourcc = drmFormatForHardwareBuffer(desc.format, &bytesPerPixel);
    if (fourcc == 0 || desc.layers != 1 || desc.stride == 0) {
        ALOGE("eglCreateImageKHR: unsupported AHardwareBuffer format=0x%x layers=%u "
              "stride=%u",
              desc.format, desc.layers, desc.stride);
        return EGL_NO_IMAGE;
    }

    const native_handle_t* handle = AHardwareBuffer_getNativeHandle(buffer);
    if (handle == nullptr || handle->numFds < 1 || handle->data[0] < 0) {
        ALOGE("eglCreateImageKHR: AHardwareBuffer has no dma-buf fd");
        return EGL_NO_IMAGE;
    }

    using CreateImageProc = EGLImage (*)(EGLDisplay, EGLContext, EGLenum,
                                         EGLClientBuffer, const EGLint*);
    static CreateImageProc createImage = reinterpret_cast<CreateImageProc>(
            eglGetProcAddress("eglCreateImageKHR"));
    if (createImage == nullptr) {
        ALOGE("eglCreateImageKHR: EGL implementation has no eglCreateImageKHR");
        return EGL_NO_IMAGE;
    }

    const EGLint attribs[] = {
            EGL_WIDTH, static_cast<EGLint>(desc.width),
            EGL_HEIGHT, static_cast<EGLint>(desc.height),
            EGL_LINUX_DRM_FOURCC_EXT, fourcc,
            EGL_DMA_BUF_PLANE0_FD_EXT, handle->data[0],
            EGL_DMA_BUF_PLANE0_OFFSET_EXT, 0,
            EGL_DMA_BUF_PLANE0_PITCH_EXT,
            static_cast<EGLint>(desc.stride * bytesPerPixel),
            EGL_NONE,
    };
    EGLImage image = createImage(display, EGL_NO_CONTEXT, EGL_LINUX_DMA_BUF_EXT, nullptr,
                                 attribs);
    if (image == EGL_NO_IMAGE) {
        ALOGE("eglCreateImageKHR: dma-buf import failed for %ux%u format=0x%x "
              "stride=%u (err=0x%x)",
              desc.width, desc.height, desc.format, desc.stride, eglGetError());
    } else if (std::getenv("DROIDLET_EGL_DEBUG") != nullptr) {
        fprintf(stderr,
                "droidlet-egl: imported %ux%u AHardwareBuffer as EGLImage "
                "pid=%d fd=%d\n",
                desc.width, desc.height, getpid(), handle->data[0]);
    }
    return image;
}

struct ManagedSurface {
    ANativeWindow* window = nullptr;
    wl_surface* waylandSurface = nullptr;
    wl_egl_window* eglWindow = nullptr;
    int width = 0;
    int height = 0;
    bool pbuffer = false;
    wl_subsurface* subsurface = nullptr;
    bool sharedSubsurface = false;
    // eglCreatePbufferSurface() is emulated with an unmapped wl_egl_window
    // because Mesa's Wayland platform exposes no EGL_PBUFFER_BIT configs.
    // Such surfaces are never presented.
    bool offscreen = false;
};

// Wayland compositors do not reliably send frame callbacks for the offscreen
// surfaces used by the bridge, so eglSwapBuffers can block indefinitely after
// a few frames.  Render to a pbuffer and pace presentation locally instead.

std::mutex gPaceMutex;
std::chrono::steady_clock::time_point gNextPresent;

void pacePresentation() {
    constexpr auto kFrameInterval = std::chrono::microseconds(16667);
    std::lock_guard lock(gPaceMutex);
    const auto now = std::chrono::steady_clock::now();
    if (gNextPresent > now) {
        std::this_thread::sleep_for(gNextPresent - now);
    }
    const auto after = std::chrono::steady_clock::now();
    gNextPresent = std::max(after, gNextPresent) + kFrameInterval;
}

void logSharedSwap() {
    if (std::getenv("DROIDLET_EGL_SUBSURFACE_STATS") == nullptr) {
        return;
    }
    static std::atomic<uint64_t> count{0};
    static std::mutex statsMutex;
    static auto start = std::chrono::steady_clock::now();
    const uint64_t frames = ++count;
    const auto now = std::chrono::steady_clock::now();
    const auto elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(now - start);
    if (elapsed.count() >= 1000) {
        ALOGI("shared EGL swaps: %.1f fps", frames * 1000.0 / elapsed.count());
        count = 0;
        start = now;
    }
}

struct HostEglState {
    std::mutex mutex;
    wl_display* waylandDisplay = nullptr;
    wl_registry* registry = nullptr;
    wl_compositor* compositor = nullptr;
    EGLDisplay eglDisplay = EGL_NO_DISPLAY;
    bool waylandEgl = false;
    bool sharedSubsurface = false;
    bool initialized = false;
    bool failed = false;
    bool tried = false;
    std::unordered_map<EGLSurface, ManagedSurface> surfaces;
};

HostEglState gState;

// EGLClientBuffers allocated by eglCreateNativeClientBufferANDROID have no
// matching destroy function.  Keep one reference for the client buffer itself
// until eglTerminate, and one extra reference for every EGLImage bound to it.
// (The image reference is dropped from eglDestroyImageKHR.)
struct ClientBufferState {
    std::mutex mutex;
    std::unordered_map<const AHardwareBuffer*, int> owned;
    std::unordered_map<EGLImage, const AHardwareBuffer*> images;
};

ClientBufferState gClientBuffers;

EGLClientBuffer createNativeClientBuffer(const EGLint* attribs) {
    EGLint width = 0;
    EGLint height = 0;
    EGLint red = 0;
    EGLint green = 0;
    EGLint blue = 0;
    EGLint alpha = 0;
    EGLint usage = 0;
    EGLint fourcc = 0;

    if (attribs != nullptr) {
        for (const EGLint* attr = attribs; attr[0] != EGL_NONE; attr += 2) {
            switch (attr[0]) {
                case EGL_WIDTH:
                    width = attr[1];
                    break;
                case EGL_HEIGHT:
                    height = attr[1];
                    break;
                case EGL_RED_SIZE:
                    red = attr[1];
                    break;
                case EGL_GREEN_SIZE:
                    green = attr[1];
                    break;
                case EGL_BLUE_SIZE:
                    blue = attr[1];
                    break;
                case EGL_ALPHA_SIZE:
                    alpha = attr[1];
                    break;
                case EGL_NATIVE_BUFFER_USAGE_ANDROID:
                    usage = attr[1];
                    break;
                case EGL_LINUX_DRM_FOURCC_EXT:
                    fourcc = attr[1];
                    break;
                default:
                    break;
            }
        }
    }

    uint32_t format = fourcc != 0 ? hardwareBufferFormatForDrmFormat(fourcc)
                                  : hardwareBufferFormatForSizes(red, green, blue, alpha);
    if (width <= 0 || height <= 0 || format == 0) {
        ALOGE("eglCreateNativeClientBufferANDROID: bad size %dx%d or format "
              "(r=%d g=%d b=%d a=%d fourcc=0x%x)",
              width, height, red, green, blue, alpha, fourcc);
        return nullptr;
    }
    if ((usage & EGL_NATIVE_BUFFER_USAGE_RENDERBUFFER_BIT_ANDROID) &&
        (usage & EGL_NATIVE_BUFFER_USAGE_TEXTURE_BIT_ANDROID)) {
        ALOGE("eglCreateNativeClientBufferANDROID: renderbuffer and texture usage "
              "are mutually exclusive");
        return nullptr;
    }

    uint64_t bufferUsage = AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN |
                           AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN;
    if (usage & EGL_NATIVE_BUFFER_USAGE_RENDERBUFFER_BIT_ANDROID) {
        bufferUsage |= AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT;
    } else if (usage & EGL_NATIVE_BUFFER_USAGE_TEXTURE_BIT_ANDROID) {
        bufferUsage |= AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE;
    } else {
        bufferUsage |= AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT |
                       AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE;
    }

    AHardwareBuffer_Desc desc = {};
    desc.width = static_cast<uint32_t>(width);
    desc.height = static_cast<uint32_t>(height);
    desc.layers = 1;
    desc.format = format;
    desc.usage = bufferUsage;

    AHardwareBuffer* buffer = nullptr;
    const int status = AHardwareBuffer_allocate(&desc, &buffer);
    if (status != 0 || buffer == nullptr) {
        ALOGE("eglCreateNativeClientBufferANDROID: allocation of %dx%d format=0x%x "
              "failed: %d",
              width, height, format, status);
        return nullptr;
    }

    {
        std::lock_guard lock(gClientBuffers.mutex);
        gClientBuffers.owned.emplace(buffer, 1);
    }
    return reinterpret_cast<EGLClientBuffer>(buffer);
}

void retainClientBufferForImage(const AHardwareBuffer* buffer, EGLImage image) {
    std::lock_guard lock(gClientBuffers.mutex);
    if (gClientBuffers.owned.find(buffer) == gClientBuffers.owned.end()) {
        return;
    }
    AHardwareBuffer_acquire(const_cast<AHardwareBuffer*>(buffer));
    gClientBuffers.images.emplace(image, buffer);
}

void releaseClientBufferForImage(EGLImage image) {
    const AHardwareBuffer* buffer = nullptr;
    {
        std::lock_guard lock(gClientBuffers.mutex);
        auto it = gClientBuffers.images.find(image);
        if (it == gClientBuffers.images.end()) {
            return;
        }
        buffer = it->second;
        gClientBuffers.images.erase(it);
    }
    AHardwareBuffer_release(const_cast<AHardwareBuffer*>(buffer));
}

void releaseOwnedClientBuffers() {
    std::vector<const AHardwareBuffer*> buffers;
    {
        std::lock_guard lock(gClientBuffers.mutex);
        for (const auto& [buffer, count] : gClientBuffers.owned) {
            for (int i = 0; i < count; ++i) {
                buffers.push_back(buffer);
            }
        }
        gClientBuffers.owned.clear();
    }
    for (const AHardwareBuffer* buffer : buffers) {
        AHardwareBuffer_release(const_cast<AHardwareBuffer*>(buffer));
    }
}

void registryGlobal(void* data, wl_registry* registry, uint32_t name, const char* interface,
                    uint32_t version) {
    (void)data;
    (void)version;
    if (std::strcmp(interface, wl_compositor_interface.name) == 0) {
        gState.compositor = static_cast<wl_compositor*>(
                wl_registry_bind(registry, name, &wl_compositor_interface, 4));
    }
}

void registryGlobalRemove(void* data, wl_registry* registry, uint32_t name) {
    (void)data;
    (void)registry;
    (void)name;
}

const wl_registry_listener kRegistryListener = {registryGlobal, registryGlobalRemove};

bool sharedSubsurfaceRequested() {
    const char* value = std::getenv("DROIDLET_EGL_SUBSURFACE");
    return value != nullptr && value[0] != '\0' &&
            std::strcmp(value, "0") != 0 && std::strcmp(value, "false") != 0;
}

bool ensureLocked() {
    if (gState.initialized) {
        return true;
    }
    if (gState.failed) {
        return false;
    }
    if (gState.tried && gState.eglDisplay == EGL_NO_DISPLAY) {
        return false;
    }
    gState.tried = true;

    auto getPlatformDisplay = reinterpret_cast<PFNEGLGETPLATFORMDISPLAYEXTPROC>(
            eglGetProcAddress("eglGetPlatformDisplayEXT"));
    const char* displayName = std::getenv("DISPLAY");
    const char* waylandName = std::getenv("WAYLAND_DISPLAY");

    if (sharedSubsurfaceRequested() &&
            droidlet::waylandHostInit() &&
            droidlet::waylandHostParentSurface() != nullptr &&
            droidlet::waylandHostCompositor() != nullptr &&
            droidlet::waylandHostSubcompositor() != nullptr &&
            getPlatformDisplay != nullptr) {
        gState.eglDisplay = getPlatformDisplay(
                EGL_PLATFORM_WAYLAND_KHR, droidlet::waylandHostDisplay(), nullptr);
        if (gState.eglDisplay != EGL_NO_DISPLAY) {
            gState.waylandEgl = true;
            gState.sharedSubsurface = true;
            gState.initialized = true;
            ALOGI("using shared Wayland subsurfaces");
            return true;
        }
    }
    // Prefer the presenter's Wayland connection even when zero-copy
    // subsurfaces were not requested.  Chromium/ANGLE acquires the embedder's
    // native EGL context for the WebView draw functor, and that only works
    // when both sides use the same EGLDisplay.
    if (gState.eglDisplay == EGL_NO_DISPLAY && getPlatformDisplay != nullptr &&
            droidlet::waylandHostInit() && droidlet::waylandHostDisplay() != nullptr) {
        gState.eglDisplay = getPlatformDisplay(
                EGL_PLATFORM_WAYLAND_KHR, droidlet::waylandHostDisplay(), nullptr);
        gState.waylandEgl = gState.eglDisplay != EGL_NO_DISPLAY;
    }

    const char* platform = std::getenv("DROIDLET_EGL_PLATFORM");
    const bool forceWayland = platform != nullptr && std::strcmp(platform, "wayland") == 0;
    const bool forceX11 = platform != nullptr && std::strcmp(platform, "x11") == 0;
    // Wayland is the primary presentation path.  Prefer it whenever a Wayland
    // display is available, even if Xwayland also exports DISPLAY; set
    // DROIDLET_EGL_PLATFORM=x11 to override.
    const bool tryWaylandFirst =
            forceWayland || (!forceX11 && (waylandName != nullptr || displayName == nullptr));

    // X11 remains a fallback for hosts without Wayland.
    if (getPlatformDisplay != nullptr && displayName != nullptr && !tryWaylandFirst) {
        gState.eglDisplay = getPlatformDisplay(EGL_PLATFORM_X11_KHR, EGL_DEFAULT_DISPLAY, nullptr);
    }

    if (gState.eglDisplay == EGL_NO_DISPLAY && waylandName != nullptr && tryWaylandFirst) {
        if (gState.waylandDisplay == nullptr) {
            gState.waylandDisplay = wl_display_connect(nullptr);
        }
        if (gState.waylandDisplay != nullptr) {
            gState.registry = wl_display_get_registry(gState.waylandDisplay);
            wl_registry_add_listener(gState.registry, &kRegistryListener, nullptr);
            if (wl_display_roundtrip(gState.waylandDisplay) >= 0 &&
                    gState.compositor != nullptr) {
                if (getPlatformDisplay != nullptr) {
                    gState.eglDisplay = getPlatformDisplay(
                            EGL_PLATFORM_WAYLAND_KHR, gState.waylandDisplay, nullptr);
                }
                if (gState.eglDisplay == EGL_NO_DISPLAY) {
                    gState.eglDisplay = eglGetDisplay(
                            reinterpret_cast<EGLNativeDisplayType>(gState.waylandDisplay));
                }
                gState.waylandEgl = gState.eglDisplay != EGL_NO_DISPLAY;
            }
        }
    }

    // Fall back to X11 when Wayland EGL is unavailable but Xwayland is
    // present, unless Wayland was explicitly requested.
    if (gState.eglDisplay == EGL_NO_DISPLAY && displayName != nullptr && !forceWayland &&
            getPlatformDisplay != nullptr) {
        gState.eglDisplay = getPlatformDisplay(EGL_PLATFORM_X11_KHR, EGL_DEFAULT_DISPLAY, nullptr);
        gState.waylandEgl = false;
    }

    if (gState.eglDisplay == EGL_NO_DISPLAY) {
        if (std::getenv("DROIDLET_EGL_DEBUG") != nullptr) {
            const char* runtimeDir = std::getenv("XDG_RUNTIME_DIR");
            fprintf(stderr,
                    "droidlet-egl: no EGL display (WAYLAND_DISPLAY=%s DISPLAY=%s "
                    "XDG_RUNTIME_DIR=%s wl_display=%p compositor=%p "
                    "getPlatformDisplay=%p errno=%d)\n",
                    waylandName ? waylandName : "(unset)",
                    displayName ? displayName : "(unset)",
                    runtimeDir ? runtimeDir : "(unset)",
                    static_cast<void*>(gState.waylandDisplay),
                    static_cast<void*>(gState.compositor),
                    reinterpret_cast<void*>(getPlatformDisplay), errno);
        }
        gState.failed = true;
        return false;
    }
    gState.initialized = true;
    return true;
}

void releaseManagedLocked(ManagedSurface& managed, bool destroyEglSurface, EGLDisplay display,
                          EGLSurface surface) {
    if (destroyEglSurface && display != EGL_NO_DISPLAY && surface != EGL_NO_SURFACE) {
        eglDestroySurface(display, surface);
    }
    if (managed.subsurface != nullptr) {
        droidlet::waylandHostUnregisterChild(managed.subsurface);
        wl_subsurface_destroy(managed.subsurface);
    }
    if (managed.eglWindow != nullptr) {
        wl_egl_window_destroy(managed.eglWindow);
    }
    if (managed.waylandSurface != nullptr) {
        wl_surface_destroy(managed.waylandSurface);
    }
    if (managed.window != nullptr) {
        ANativeWindow_release(managed.window);
    }
    managed = {};
}

bool copyToWindow(const ManagedSurface& managed, const std::vector<uint8_t>& pixels) {
    ANativeWindow_Buffer buffer;
    ARect dirtyBounds = {0, 0, managed.width, managed.height};
    if (ANativeWindow_lock(managed.window, &buffer, &dirtyBounds) != 0) {
        if (std::getenv("DROIDLET_EGL_DEBUG") != nullptr) {
            static std::atomic<uint64_t> failures{0};
            if ((failures++ % 120) == 0) {
                fprintf(stderr, "droidlet-egl: window lock failed pid=%d window=%p %dx%d\n",
                        getpid(), static_cast<void*>(managed.window), managed.width,
                        managed.height);
            }
        }
        return false;
    }

    const int32_t copyWidth = std::min(managed.width, buffer.width);
    const int32_t copyHeight = std::min(managed.height, buffer.height);
    const bool bgra = buffer.format == kWindowFormatBgra8888;
    const bool rgb565 = buffer.format == kWindowFormatRgb565;
    const size_t dstStride = static_cast<size_t>(buffer.stride) * (rgb565 ? 2 : 4);
    const uint8_t* srcBase = pixels.data();
    uint8_t* dstBase = static_cast<uint8_t*>(buffer.bits);

    for (int32_t y = 0; y < copyHeight; ++y) {
        const uint8_t* src =
                srcBase + static_cast<size_t>(managed.height - 1 - y) * managed.width * 4;
        uint8_t* dst = dstBase + static_cast<size_t>(y) * dstStride;
        if (rgb565) {
            uint16_t* dst565 = reinterpret_cast<uint16_t*>(dst);
            for (int32_t x = 0; x < copyWidth; ++x) {
                const uint8_t r = src[x * 4 + 0];
                const uint8_t g = src[x * 4 + 1];
                const uint8_t b = src[x * 4 + 2];
                dst565[x] = static_cast<uint16_t>(((r >> 3) << 11) | ((g >> 2) << 5) | (b >> 3));
            }
        } else if (bgra) {
            for (int32_t x = 0; x < copyWidth; ++x) {
                dst[x * 4 + 0] = src[x * 4 + 2];
                dst[x * 4 + 1] = src[x * 4 + 1];
                dst[x * 4 + 2] = src[x * 4 + 0];
                dst[x * 4 + 3] = src[x * 4 + 3];
            }
        } else {
            std::memcpy(dst, src, static_cast<size_t>(copyWidth) * 4);
        }
    }

    ANativeWindow_unlockAndPost(managed.window);
    return true;
}

}  // namespace

bool hostEglOwnsDisplay(EGLDisplay display) {
    std::lock_guard lock(gState.mutex);
    return display != EGL_NO_DISPLAY && display == gState.eglDisplay;
}

EGLDisplay hostEglGetDisplay(EGLNativeDisplayType) {
    std::lock_guard lock(gState.mutex);

    if (ensureLocked()) {
        return gState.eglDisplay;
    }
    return EGL_NO_DISPLAY;
}

EGLImage hostEglCreateImageKHR(EGLDisplay display, EGLContext context, EGLenum target,
                               EGLClientBuffer buffer, const EGLint* attribs) {
    if (target == EGL_NATIVE_BUFFER_ANDROID) {
        const auto* hardwareBuffer = reinterpret_cast<const AHardwareBuffer*>(buffer);
        EGLImage image = importHardwareBufferAsEGLImage(display, hardwareBuffer);
        if (image != EGL_NO_IMAGE) {
            retainClientBufferForImage(hardwareBuffer, image);
        }
        return image;
    }

    using CreateImageProc = EGLImage (*)(EGLDisplay, EGLContext, EGLenum,
                                         EGLClientBuffer, const EGLint*);
    static CreateImageProc createImage = reinterpret_cast<CreateImageProc>(
            eglGetProcAddress("eglCreateImageKHR"));
    if (createImage == nullptr) {
        return EGL_NO_IMAGE;
    }
    return createImage(display, context, target, buffer, attribs);
}

EGLBoolean hostEglDestroyImageKHR(EGLDisplay display, EGLImage image) {
    using DestroyImageProc = EGLBoolean (*)(EGLDisplay, EGLImage);
    static DestroyImageProc destroyImage = reinterpret_cast<DestroyImageProc>(
            eglGetProcAddress("eglDestroyImageKHR"));
    if (destroyImage == nullptr) {
        return EGL_FALSE;
    }
    const EGLBoolean result = destroyImage(display, image);
    releaseClientBufferForImage(image);
    return result;
}

EGLClientBuffer hostEglCreateNativeClientBufferANDROID(const EGLint* attribs) {
    return createNativeClientBuffer(attribs);
}

EGLClientBuffer hostEglGetNativeClientBufferANDROID(const AHardwareBuffer* buffer) {
    return const_cast<void*>(static_cast<const void*>(buffer));
}

EGLBoolean hostEglMakeCurrent(EGLDisplay display, EGLSurface draw, EGLSurface read,
                              EGLContext context) {
    const EGLBoolean result = eglMakeCurrent(display, draw, read, context);
    if (std::getenv("DROIDLET_EGL_DEBUG") != nullptr) {
        fprintf(stderr,
                "droidlet-egl: makeCurrent pid=%d tid=%ld display=%p draw=%p read=%p "
                "context=%p -> %d err=0x%x\n",
                getpid(), threadId(), static_cast<void*>(display), static_cast<void*>(draw),
                static_cast<void*>(read), static_cast<void*>(context), result,
                eglGetError());
    }
    return result;
}

EGLBoolean hostEglTerminate(EGLDisplay display) {
    std::lock_guard lock(gState.mutex);
    if (display != gState.eglDisplay) {
        return eglTerminate(display);
    }
    for (auto& [surface, managed] : gState.surfaces) {
        releaseManagedLocked(managed, false, EGL_NO_DISPLAY, surface);
    }
    gState.surfaces.clear();
    releaseOwnedClientBuffers();
    // Do not terminate the shared host EGLDisplay.  hwui's RenderThread and
    // the presenter use the same Mesa display object, and a NativeActivity's
    // eglTerminate() during teardown would otherwise invalidate their context
    // (EGL_BAD_DISPLAY, followed by an hwui abort).
    gState.initialized = false;
    gState.tried = false;
    return EGL_TRUE;
}

EGLBoolean hostEglChooseConfig(EGLDisplay display, const EGLint* attribList,
                               EGLConfig* configs, EGLint configSize,
                               EGLint* numConfig) {
    if (display != gState.eglDisplay || attribList == nullptr) {
        return eglChooseConfig(display, attribList, configs, configSize, numConfig);
    }

    // WebGL asks for EGL_PBUFFER_BIT.  Mesa's Wayland platform only exposes
    // EGL_WINDOW_BIT configs, so ask for those and emulate the pbuffer with an
    // unmapped wl_egl_window in hostEglCreatePbufferSurface().
    std::vector<EGLint> rewritten;
    for (const EGLint* attr = attribList; attr[0] != EGL_NONE; attr += 2) {
        rewritten.push_back(attr[0]);
        EGLint value = attr[1];
        if (attr[0] == EGL_SURFACE_TYPE && (value & EGL_PBUFFER_BIT) != 0 &&
                (value & EGL_WINDOW_BIT) == 0) {
            value = (value & ~EGL_PBUFFER_BIT) | EGL_WINDOW_BIT;
        }
        rewritten.push_back(value);
    }
    rewritten.push_back(EGL_NONE);
    return eglChooseConfig(display, rewritten.data(), configs, configSize, numConfig);
}

EGLSurface hostEglCreatePbufferSurface(EGLDisplay display, EGLConfig config,
                                       const EGLint* attribs) {
    std::lock_guard lock(gState.mutex);
    if (!ensureLocked() || display != gState.eglDisplay || !gState.waylandEgl ||
            gState.compositor == nullptr) {
        return eglCreatePbufferSurface(display, config, attribs);
    }

    int width = 1;
    int height = 1;
    if (attribs != nullptr) {
        for (const EGLint* attr = attribs; attr[0] != EGL_NONE; attr += 2) {
            if (attr[0] == EGL_WIDTH && attr[1] > 0) {
                width = attr[1];
            } else if (attr[0] == EGL_HEIGHT && attr[1] > 0) {
                height = attr[1];
            }
        }
    }

    wl_surface* waylandSurface = wl_compositor_create_surface(gState.compositor);
    if (waylandSurface == nullptr) {
        return EGL_NO_SURFACE;
    }
    wl_egl_window* eglWindow = wl_egl_window_create(waylandSurface, width, height);
    if (eglWindow == nullptr) {
        wl_surface_destroy(waylandSurface);
        return EGL_NO_SURFACE;
    }
    EGLSurface surface = eglCreateWindowSurface(
            gState.eglDisplay, config, reinterpret_cast<EGLNativeWindowType>(eglWindow),
            nullptr);
    if (surface == EGL_NO_SURFACE) {
        wl_egl_window_destroy(eglWindow);
        wl_surface_destroy(waylandSurface);
        return EGL_NO_SURFACE;
    }
    gState.surfaces[surface] =
            ManagedSurface{nullptr, waylandSurface, eglWindow, width, height, false,
                           nullptr, false, true};
    return surface;
}

EGLSurface hostEglCreateWindowSurface(EGLDisplay display, EGLConfig config,
                                      ANativeWindow* window, const EGLint* attribs) {
    std::lock_guard lock(gState.mutex);
    if (std::getenv("DROIDLET_EGL_DEBUG") != nullptr) {
        fprintf(stderr,
                "droidlet-egl: createWindowSurface pid=%d display=%p window=%p %dx%d\n",
                getpid(), static_cast<void*>(display), static_cast<void*>(window),
                window != nullptr ? ANativeWindow_getWidth(window) : -1,
                window != nullptr ? ANativeWindow_getHeight(window) : -1);
    }
    if (!ensureLocked() || display != gState.eglDisplay || window == nullptr) {
        // Passing an Android ANativeWindow to desktop EGL is invalid.  No
        // window surface is available without the Wayland bridge.
        return EGL_NO_SURFACE;
    }

    const int width = std::max(1, ANativeWindow_getWidth(window));
    const int height = std::max(1, ANativeWindow_getHeight(window));

    // On a Wayland EGL display, render into a normal window surface backed by
    // an unmapped wl_surface.  It has no xdg_toplevel role, so the compositor
    // never displays it; it is only an offscreen render target.  This replaces
    // the per-window pbuffer with the WSI path Mesa is tuned for.
    if (gState.sharedSubsurface) {
        int layerX = 0;
        int layerY = 0;
        int layerZ = 0;
        bool shareable = true;
        droidlet::waylandHostLayerInfo(window, &layerX, &layerY, nullptr, nullptr, &layerZ,
                                       nullptr, &shareable);
        if (shareable) {
            std::lock_guard<std::recursive_mutex> lock(droidlet::waylandHostMutex());
            wl_surface* waylandSurface =
                    wl_compositor_create_surface(droidlet::waylandHostCompositor());
            if (waylandSurface != nullptr) {
                wl_egl_window* eglWindow = wl_egl_window_create(waylandSurface, width, height);
                if (eglWindow != nullptr) {
                    EGLSurface surface = eglCreateWindowSurface(
                            gState.eglDisplay, config,
                            reinterpret_cast<EGLNativeWindowType>(eglWindow), attribs);
                    if (surface != EGL_NO_SURFACE) {
                        wl_subsurface* subsurface = wl_subcompositor_get_subsurface(
                                droidlet::waylandHostSubcompositor(), waylandSurface,
                                droidlet::waylandHostParentSurface());
                        if (subsurface != nullptr) {
                            if (std::getenv("DROIDLET_COMPOSER_DEBUG") != nullptr) {
                                fprintf(stderr, "native-egl: shared child %dx%d at %d,%d z=%d\n",
                                        width, height, layerX, layerY, layerZ);
                            }
                            wl_subsurface_set_position(subsurface, layerX, layerY);
                            wl_subsurface_set_desync(subsurface);
                            droidlet::waylandHostRegisterChild(
                                    subsurface, waylandSurface, layerZ);
                            wl_region* empty = wl_compositor_create_region(
                                    droidlet::waylandHostCompositor());
                            if (empty != nullptr) {
                                wl_surface_set_input_region(waylandSurface, empty);
                                wl_region_destroy(empty);
                            }
                            // App buffers often carry alpha=0 in untouched
                            // pixels (GL clears with alpha 0).  The layer is
                            // opaque, so tell the compositor to ignore alpha.
                            wl_region* opaque = wl_compositor_create_region(
                                    droidlet::waylandHostCompositor());
                            if (opaque != nullptr) {
                                wl_region_add(opaque, 0, 0, width, height);
                                wl_surface_set_opaque_region(waylandSurface, opaque);
                                wl_region_destroy(opaque);
                            }
                            wl_surface_commit(waylandSurface);
                            ANativeWindow_acquire(window);
                            gState.surfaces[surface] = ManagedSurface{
                                    window, waylandSurface, eglWindow, width, height, false,
                                    subsurface, true};
                            droidlet::waylandHostSetLayerShared(window, true);
                            return surface;
                        }
                    }
                    wl_egl_window_destroy(eglWindow);
                }
                wl_surface_destroy(waylandSurface);
            }
            ALOGW("failed to create shared Wayland subsurface; falling back");
        }
        // If the layer state is not representable as a subsurface, fall
        // through to the unmapped window surface + readback path.  The host
        // composer will draw that layer into the effect overlay.
        droidlet::waylandHostSetLayerShared(window, false);
    }

    const bool forcePbuffer = std::getenv("DROIDLET_EGL_PBUFFER") != nullptr;
    wl_compositor* compositor = gState.compositor != nullptr
            ? gState.compositor : droidlet::waylandHostCompositor();
    if (!forcePbuffer && gState.waylandEgl && compositor != nullptr) {
        wl_surface* waylandSurface = wl_compositor_create_surface(compositor);
        if (waylandSurface != nullptr) {
            wl_egl_window* eglWindow = wl_egl_window_create(waylandSurface, width, height);
            if (eglWindow != nullptr) {
                EGLSurface surface = eglCreateWindowSurface(
                        gState.eglDisplay, config,
                        reinterpret_cast<EGLNativeWindowType>(eglWindow), attribs);
                if (surface != EGL_NO_SURFACE) {
                    static bool logged = false;
                    if (!logged) {
                        logged = true;
                        ALOGI("using unmapped Wayland window surfaces");
                    }
                    ANativeWindow_acquire(window);
                    gState.surfaces[surface] = ManagedSurface{
                            window, waylandSurface, eglWindow, width, height, false};
                    return surface;
                }
                wl_egl_window_destroy(eglWindow);
            }
            wl_surface_destroy(waylandSurface);
        }
        // Fall through to a pbuffer if the config cannot make a window surface.
    }

    const EGLint pbufferAttribs[] = {
            EGL_WIDTH, width,
            EGL_HEIGHT, height,
            EGL_NONE,
    };
    EGLSurface surface = eglCreatePbufferSurface(gState.eglDisplay, config, pbufferAttribs);
    if (surface != EGL_NO_SURFACE) {
        static bool logged = false;
        if (!logged) {
            logged = true;
            ALOGI("using pbuffer surfaces");
        }
        ANativeWindow_acquire(window);
        gState.surfaces[surface] = ManagedSurface{window, nullptr, nullptr, width, height, true};
        return surface;
    }
    return EGL_NO_SURFACE;
}

EGLBoolean hostEglDestroySurface(EGLDisplay display, EGLSurface surface) {
    std::lock_guard lock(gState.mutex);
    if (std::getenv("DROIDLET_EGL_DEBUG") != nullptr) {
        fprintf(stderr, "droidlet-egl: destroySurface pid=%d display=%p surface=%p\n",
                getpid(), static_cast<void*>(display), static_cast<void*>(surface));
    }
    auto it = gState.surfaces.find(surface);
    if (it != gState.surfaces.end()) {
        ManagedSurface managed = it->second;
        gState.surfaces.erase(it);
        releaseManagedLocked(managed, true, display, surface);
        return EGL_TRUE;
    }
    return eglDestroySurface(display, surface);
}

EGLBoolean hostEglSwapBuffers(EGLDisplay display, EGLSurface surface) {
    if (std::getenv("DROIDLET_EGL_DEBUG") != nullptr) {
        static std::atomic<uint64_t> entries{0};
        const uint64_t n = entries++;
        if (n < 6 || (n % 600) == 0) {
            fprintf(stderr, "droidlet-egl: swap entry pid=%d tid=%ld display=%p surface=%p n=%llu\n",
                    getpid(), threadId(), static_cast<void*>(display),
                    static_cast<void*>(surface), static_cast<unsigned long long>(n));
        }
    }
    ManagedSurface managed;
    {
        std::lock_guard lock(gState.mutex);
        auto it = gState.surfaces.find(surface);
        if (it == gState.surfaces.end()) {
            if (std::getenv("DROIDLET_EGL_DEBUG") != nullptr) {
                fprintf(stderr, "droidlet-egl: unmanaged swap pid=%d display=%p surface=%p\n",
                        getpid(), static_cast<void*>(display), static_cast<void*>(surface));
            }
            return eglSwapBuffers(display, surface);
        }
        managed = it->second;
    }

    if (managed.offscreen) {
        // Emulated pbuffer (WebGL/offscreen rendering).  There is no window
        // to present to, and no ANativeWindow to copy into.
        return EGL_TRUE;
    }

    if (managed.sharedSubsurface) {
        if (std::getenv("DROIDLET_EGL_DEBUG") != nullptr) {
            static std::atomic<uint64_t> count{0};
            if ((count++ % 120) == 0) {
                fprintf(stderr, "droidlet-egl: shared swap pid=%d display=%p surface=%p\n",
                        getpid(), static_cast<void*>(display), static_cast<void*>(surface));
            }
        }
        EGLBoolean result;
        {
            std::lock_guard<std::recursive_mutex> lock(droidlet::waylandHostMutex());
            if (managed.subsurface != nullptr && managed.window != nullptr) {
                int layerX = 0;
                int layerY = 0;
                int layerZ = 0;
                if (droidlet::waylandHostLayerInfo(managed.window, &layerX, &layerY, nullptr,
                                                   nullptr, &layerZ, nullptr, nullptr)) {
                    wl_subsurface_set_position(managed.subsurface, layerX, layerY);
                    droidlet::waylandHostUpdateChildZ(
                            managed.subsurface, managed.waylandSurface, layerZ);
                }
            }
            // Do not wait for a frame callback while holding the shared
            // Wayland lock: the presenter thread needs it to dispatch events.
            eglSwapInterval(display, 0);
            result = eglSwapBuffers(display, surface);
            wl_display_flush(droidlet::waylandHostDisplay());
        }
        droidlet::waylandHostRecordSwap();
        logSharedSwap();
        // The app's swap is unthrottled with interval 0; cap it at the host's
        // 60 Hz presentation cadence without holding the Wayland lock.
        pacePresentation();
        return result;
    }

    if (std::getenv("DROIDLET_EGL_DEBUG") != nullptr) {
        static std::atomic<uint64_t> count{0};
        const uint64_t n = count++;
        if (n < 3 || (n % 120) == 0) {
            fprintf(stderr, "droidlet-egl: copy swap pid=%d display=%p surface=%p "
                            "window=%p %dx%d n=%llu\n",
                    getpid(), static_cast<void*>(display), static_cast<void*>(surface),
                    static_cast<void*>(managed.window), managed.width, managed.height,
                    static_cast<unsigned long long>(n));
            fprintf(stderr, "droidlet-egl:   window size now %dx%d\n",
                    ANativeWindow_getWidth(managed.window),
                    ANativeWindow_getHeight(managed.window));
        }
    }

    // Both paths copy the rendered frame; pace presentation locally so an
    // unmapped window surface with a zero swap interval does not busy-loop.
    pacePresentation();

    std::vector<uint8_t> pixels(
            static_cast<size_t>(managed.width) * static_cast<size_t>(managed.height) * 4);
    glPixelStorei(GL_PACK_ALIGNMENT, 4);
    while (glGetError() != GL_NO_ERROR) {
    }
    glReadPixels(0, 0, managed.width, managed.height, GL_RGBA, GL_UNSIGNED_BYTE, pixels.data());
    if (glGetError() == GL_NO_ERROR) {
        copyToWindow(managed, pixels);
    }

    // The surface is deliberately unmapped and the frame was already copied
    // into the Android window buffer above.  Do not call Mesa's
    // eglSwapBuffers(): there is no Wayland frame callback for an unmapped
    // surface, and tearing down the surface while a swap is pending (as Gecko
    // does around screenshot/thumbnail capture) crashes inside libEGL.
    return EGL_TRUE;
}

}  // namespace android

// bionic_translation resolves the `bionic_` prefix first when it relocates
// application libraries.  These hooks route native Android EGL calls through
// the same host bridge used by the framework EGL JNI, so NDK apps can create a
// window surface from an ANativeWindow and have it presented to the host.

extern "C" {

__attribute__((visibility("default")))
EGLDisplay bionic_eglGetDisplay(EGLNativeDisplayType nativeDisplay);
__attribute__((visibility("default")))
EGLDisplay bionic_eglGetPlatformDisplay(EGLenum platform, void* nativeDisplay,
                                        const EGLAttrib* attribList);
__attribute__((visibility("default")))
EGLDisplay bionic_eglGetPlatformDisplayEXT(EGLenum platform, void* nativeDisplay,
                                           const EGLint* attribList);
__attribute__((visibility("default")))
EGLBoolean bionic_eglGetConfigs(EGLDisplay display, EGLConfig* configs, EGLint configSize,
                                EGLint* numConfig);
__attribute__((visibility("default")))
EGLBoolean bionic_eglGetConfigAttrib(EGLDisplay display, EGLConfig config, EGLint attribute,
                                     EGLint* value);
__attribute__((visibility("default")))
EGLBoolean bionic_eglChooseConfig(EGLDisplay display, const EGLint* attribList,
                                  EGLConfig* configs, EGLint configSize,
                                  EGLint* numConfig);
__attribute__((visibility("default")))
EGLSurface bionic_eglCreateWindowSurface(EGLDisplay display, EGLConfig config,
                                         EGLNativeWindowType window, const EGLint* attribs);
__attribute__((visibility("default")))
EGLSurface bionic_eglCreatePbufferSurface(EGLDisplay display, EGLConfig config,
                                          const EGLint* attribs);
__attribute__((visibility("default")))
EGLBoolean bionic_eglDestroySurface(EGLDisplay display, EGLSurface surface);
__attribute__((visibility("default")))
EGLBoolean bionic_eglMakeCurrent(EGLDisplay display, EGLSurface draw, EGLSurface read,
                                 EGLContext context);
__attribute__((visibility("default")))
EGLBoolean bionic_eglSwapBuffers(EGLDisplay display, EGLSurface surface);
__attribute__((visibility("default")))
EGLBoolean bionic_eglSwapBuffersWithDamageKHR(EGLDisplay display, EGLSurface surface,
                                              const EGLint* rects, EGLint nRects);
__attribute__((visibility("default")))
EGLBoolean bionic_eglSwapBuffersWithDamageEXT(EGLDisplay display, EGLSurface surface,
                                              const EGLint* rects, EGLint nRects);
__attribute__((visibility("default")))
EGLBoolean bionic_eglTerminate(EGLDisplay display);
__attribute__((visibility("default")))
EGLClientBuffer bionic_eglGetNativeClientBufferANDROID(const AHardwareBuffer* buffer);
__attribute__((visibility("default")))
EGLClientBuffer bionic_eglCreateNativeClientBufferANDROID(const EGLint* attribs);
__attribute__((visibility("default")))
EGLImage bionic_eglCreateImageKHR(EGLDisplay display, EGLContext context, EGLenum target,
                                  EGLClientBuffer buffer, const EGLint* attribs);
__attribute__((visibility("default")))
EGLBoolean bionic_eglDestroyImageKHR(EGLDisplay display, EGLImage image);

__attribute__((visibility("default")))
void* bionic_eglGetProcAddress(const char* procName) {
    if (procName == nullptr) {
        return nullptr;
    }
    if (std::strcmp(procName, "eglGetNativeClientBufferANDROID") == 0) {
        return reinterpret_cast<void*>(&bionic_eglGetNativeClientBufferANDROID);
    }
    if (std::strcmp(procName, "eglCreateNativeClientBufferANDROID") == 0) {
        return reinterpret_cast<void*>(&bionic_eglCreateNativeClientBufferANDROID);
    }
    if (std::strcmp(procName, "eglCreateImageKHR") == 0) {
        return reinterpret_cast<void*>(&bionic_eglCreateImageKHR);
    }
    if (std::strcmp(procName, "eglDestroyImageKHR") == 0) {
        return reinterpret_cast<void*>(&bionic_eglDestroyImageKHR);
    }
    // Gecko resolves its EGL entry points with eglGetProcAddress().  If that
    // returns Mesa's raw functions they bypass this bridge: window surfaces
    // are created by the bridge but swapped/terminated by Mesa directly, which
    // crashes when Gecko tears a surface down around a pending swap.
    if (std::strcmp(procName, "eglGetDisplay") == 0) {
        return reinterpret_cast<void*>(&bionic_eglGetDisplay);
    }
    if (std::strcmp(procName, "eglGetPlatformDisplay") == 0) {
        return reinterpret_cast<void*>(&bionic_eglGetPlatformDisplay);
    }
    if (std::strcmp(procName, "eglGetPlatformDisplayEXT") == 0) {
        return reinterpret_cast<void*>(&bionic_eglGetPlatformDisplayEXT);
    }
    if (std::strcmp(procName, "eglChooseConfig") == 0) {
        return reinterpret_cast<void*>(&bionic_eglChooseConfig);
    }
    if (std::strcmp(procName, "eglGetConfigs") == 0) {
        return reinterpret_cast<void*>(&bionic_eglGetConfigs);
    }
    if (std::strcmp(procName, "eglGetConfigAttrib") == 0) {
        return reinterpret_cast<void*>(&bionic_eglGetConfigAttrib);
    }
    if (std::strcmp(procName, "eglCreateWindowSurface") == 0) {
        return reinterpret_cast<void*>(&bionic_eglCreateWindowSurface);
    }
    if (std::strcmp(procName, "eglCreatePbufferSurface") == 0) {
        return reinterpret_cast<void*>(&bionic_eglCreatePbufferSurface);
    }
    if (std::strcmp(procName, "eglDestroySurface") == 0) {
        return reinterpret_cast<void*>(&bionic_eglDestroySurface);
    }
    if (std::strcmp(procName, "eglMakeCurrent") == 0) {
        return reinterpret_cast<void*>(&bionic_eglMakeCurrent);
    }
    if (std::strcmp(procName, "eglSwapBuffers") == 0) {
        return reinterpret_cast<void*>(&bionic_eglSwapBuffers);
    }
    if (std::strcmp(procName, "eglSwapBuffersWithDamageKHR") == 0) {
        return reinterpret_cast<void*>(&bionic_eglSwapBuffersWithDamageKHR);
    }
    if (std::strcmp(procName, "eglSwapBuffersWithDamageEXT") == 0) {
        return reinterpret_cast<void*>(&bionic_eglSwapBuffersWithDamageEXT);
    }
    if (std::strcmp(procName, "eglTerminate") == 0) {
        return reinterpret_cast<void*>(&bionic_eglTerminate);
    }
    return reinterpret_cast<void*>(eglGetProcAddress(procName));
}

__attribute__((visibility("default")))
EGLDisplay bionic_eglGetDisplay(EGLNativeDisplayType nativeDisplay) {
    return android::hostEglGetDisplay(nativeDisplay);
}

/*
 * Chromium asks for EGL_PLATFORM_ANDROID_KHR (or ANGLE) through the platform
 * display entry points.  Mesa has no Android platform, and its Wayland
 * display exposes no pbuffer configs; use the same host bridge display the
 * rest of droidlet uses so pbuffer requests are rewritten and emulated.
 */
__attribute__((visibility("default")))
EGLDisplay bionic_eglGetPlatformDisplay(EGLenum platform, void* nativeDisplay,
                                        const EGLAttrib* attribList) {
    (void)platform;
    (void)attribList;
    return android::hostEglGetDisplay(reinterpret_cast<EGLNativeDisplayType>(nativeDisplay));
}

__attribute__((visibility("default")))
EGLDisplay bionic_eglGetPlatformDisplayEXT(EGLenum platform, void* nativeDisplay,
                                           const EGLint* attribList) {
    (void)platform;
    (void)attribList;
    return android::hostEglGetDisplay(reinterpret_cast<EGLNativeDisplayType>(nativeDisplay));
}

__attribute__((visibility("default")))
EGLBoolean bionic_eglGetConfigs(EGLDisplay display, EGLConfig* configs, EGLint configSize,
                                EGLint* numConfig) {
    return eglGetConfigs(display, configs, configSize, numConfig);
}

/*
 * ANGLE's GL backend enumerates the native configs and filters them itself
 * instead of relying on eglChooseConfig.  The host Wayland platform only
 * reports EGL_WINDOW_BIT configs, so advertise EGL_PBUFFER_BIT as well:
 * hostEglCreatePbufferSurface() emulates pbuffers with unmapped Wayland
 * window surfaces on the same display.
 */
__attribute__((visibility("default")))
EGLBoolean bionic_eglGetConfigAttrib(EGLDisplay display, EGLConfig config, EGLint attribute,
                                     EGLint* value) {
    EGLBoolean result = eglGetConfigAttrib(display, config, attribute, value);
    if (result == EGL_TRUE && attribute == EGL_SURFACE_TYPE && value != nullptr &&
            android::hostEglOwnsDisplay(display)) {
        *value |= EGL_PBUFFER_BIT;
    }
    return result;
}

__attribute__((visibility("default")))
EGLBoolean bionic_eglChooseConfig(EGLDisplay display, const EGLint* attribList,
                                  EGLConfig* configs, EGLint configSize,
                                  EGLint* numConfig) {
    return android::hostEglChooseConfig(display, attribList, configs, configSize, numConfig);
}

__attribute__((visibility("default")))
EGLSurface bionic_eglCreateWindowSurface(EGLDisplay display, EGLConfig config,
                                         EGLNativeWindowType window, const EGLint* attribs) {
    return android::hostEglCreateWindowSurface(
            display, config, reinterpret_cast<ANativeWindow*>(window), attribs);
}

__attribute__((visibility("default")))
EGLSurface bionic_eglCreatePbufferSurface(EGLDisplay display, EGLConfig config,
                                          const EGLint* attribs) {
    return android::hostEglCreatePbufferSurface(display, config, attribs);
}

__attribute__((visibility("default")))
EGLBoolean bionic_eglDestroySurface(EGLDisplay display, EGLSurface surface) {
    return android::hostEglDestroySurface(display, surface);
}

__attribute__((visibility("default")))
EGLBoolean bionic_eglMakeCurrent(EGLDisplay display, EGLSurface draw, EGLSurface read,
                                 EGLContext context) {
    return android::hostEglMakeCurrent(display, draw, read, context);
}

__attribute__((visibility("default")))
EGLClientBuffer bionic_eglGetNativeClientBufferANDROID(const AHardwareBuffer* buffer) {
    return android::hostEglGetNativeClientBufferANDROID(buffer);
}

__attribute__((visibility("default")))
EGLClientBuffer bionic_eglCreateNativeClientBufferANDROID(const EGLint* attribs) {
    return android::hostEglCreateNativeClientBufferANDROID(attribs);
}

__attribute__((visibility("default")))
EGLImage bionic_eglCreateImageKHR(EGLDisplay display, EGLContext context, EGLenum target,
                                  EGLClientBuffer buffer, const EGLint* attribs) {
    return android::hostEglCreateImageKHR(display, context, target, buffer, attribs);
}

__attribute__((visibility("default")))
EGLBoolean bionic_eglDestroyImageKHR(EGLDisplay display, EGLImage image) {
    return android::hostEglDestroyImageKHR(display, image);
}

__attribute__((visibility("default")))
EGLBoolean bionic_eglSwapBuffers(EGLDisplay display, EGLSurface surface) {
    return android::hostEglSwapBuffers(display, surface);
}

// Gecko uses eglSwapBuffersWithDamage when the compositor reports a damage
// region.  The host bridge already copies the whole frame, so the rectangle
// list only matters for the zero-copy (shared subsurface) path, where the
// regular swap is enough.  Without this hook Gecko calls Mesa's
// implementation directly and crashes while the surface is being replaced.
__attribute__((visibility("default")))
EGLBoolean bionic_eglSwapBuffersWithDamageKHR(EGLDisplay display, EGLSurface surface,
                                              const EGLint* rects, EGLint nRects) {
    (void)rects;
    (void)nRects;
    return android::hostEglSwapBuffers(display, surface);
}

__attribute__((visibility("default")))
EGLBoolean bionic_eglSwapBuffersWithDamageEXT(EGLDisplay display, EGLSurface surface,
                                              const EGLint* rects, EGLint nRects) {
    return bionic_eglSwapBuffersWithDamageKHR(display, surface, rects, nRects);
}

__attribute__((visibility("default")))
EGLBoolean bionic_eglTerminate(EGLDisplay display) {
    return android::hostEglTerminate(display);
}

}  // extern "C"
