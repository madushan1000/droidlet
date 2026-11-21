/*
 * Host stub for the AAudio NDK.
 *
 * There is no audio HAL or AudioFlinger in the host runtime.  Chromium's
 * libwebviewchromium links against libaaudio.so directly, so every exported
 * entry point must exist for the bionic loader to relocate it.  Builders are
 * real objects (so callers can set properties), but opening a stream reports
 * AAUDIO_ERROR_UNAVAILABLE and the app can fall back to another audio path.
 */

#include <aaudio/AAudio.h>

#include <cstdint>
#include <cstdlib>
#include <new>

struct AAudioStreamBuilderStruct {
    int32_t deviceId = 0;
    int32_t sampleRate = 0;
    int32_t channelCount = 0;
    int32_t framesPerDataCallback = 0;
    int32_t bufferCapacityInFrames = 0;
    aaudio_format_t format = AAUDIO_FORMAT_UNSPECIFIED;
    aaudio_direction_t direction = AAUDIO_DIRECTION_OUTPUT;
    aaudio_sharing_mode_t sharingMode = AAUDIO_SHARING_MODE_SHARED;
    aaudio_performance_mode_t performanceMode = AAUDIO_PERFORMANCE_MODE_NONE;
    aaudio_usage_t usage = AAUDIO_USAGE_MEDIA;
    aaudio_content_type_t contentType = AAUDIO_CONTENT_TYPE_MUSIC;
    aaudio_input_preset_t inputPreset = AAUDIO_INPUT_PRESET_VOICE_RECOGNITION;
    aaudio_allowed_capture_policy_t allowedCapturePolicy =
            AAUDIO_ALLOW_CAPTURE_BY_ALL;
    aaudio_session_id_t sessionId = AAUDIO_SESSION_ID_NONE;
    aaudio_channel_mask_t channelMask = 0;
    AAudioStream_dataCallback dataCallback = nullptr;
    void* dataCallbackUserData = nullptr;
    AAudioStream_errorCallback errorCallback = nullptr;
    void* errorCallbackUserData = nullptr;
};

struct AAudioStreamStruct {
    aaudio_format_t format = AAUDIO_FORMAT_UNSPECIFIED;
    int32_t sampleRate = 0;
    int32_t channelCount = 0;
    int64_t framesWritten = 0;
    int64_t framesRead = 0;
};

extern "C" {

const char* AAudio_convertResultToText(aaudio_result_t returnCode) {
    switch (returnCode) {
        case AAUDIO_OK: return "AAUDIO_OK";
        case AAUDIO_ERROR_DISCONNECTED: return "AAUDIO_ERROR_DISCONNECTED";
        case AAUDIO_ERROR_ILLEGAL_ARGUMENT: return "AAUDIO_ERROR_ILLEGAL_ARGUMENT";
        case AAUDIO_ERROR_INTERNAL: return "AAUDIO_ERROR_INTERNAL";
        case AAUDIO_ERROR_INVALID_STATE: return "AAUDIO_ERROR_INVALID_STATE";
        case AAUDIO_ERROR_UNIMPLEMENTED: return "AAUDIO_ERROR_UNIMPLEMENTED";
        case AAUDIO_ERROR_UNAVAILABLE: return "AAUDIO_ERROR_UNAVAILABLE";
        case AAUDIO_ERROR_NO_FREE_HANDLES: return "AAUDIO_ERROR_NO_FREE_HANDLES";
        case AAUDIO_ERROR_TIMEOUT: return "AAUDIO_ERROR_TIMEOUT";
        default: return "AAUDIO_ERROR_UNKNOWN";
    }
}

const char* AAudio_convertStreamStateToText(aaudio_stream_state_t state) {
    switch (state) {
        case AAUDIO_STREAM_STATE_UNINITIALIZED: return "UNINITIALIZED";
        case AAUDIO_STREAM_STATE_OPEN: return "OPEN";
        case AAUDIO_STREAM_STATE_STARTING: return "STARTING";
        case AAUDIO_STREAM_STATE_STARTED: return "STARTED";
        case AAUDIO_STREAM_STATE_PAUSING: return "PAUSING";
        case AAUDIO_STREAM_STATE_PAUSED: return "PAUSED";
        case AAUDIO_STREAM_STATE_STOPPING: return "STOPPING";
        case AAUDIO_STREAM_STATE_STOPPED: return "STOPPED";
        case AAUDIO_STREAM_STATE_CLOSING: return "CLOSING";
        case AAUDIO_STREAM_STATE_CLOSED: return "CLOSED";
        default: return "UNKNOWN";
    }
}

aaudio_result_t AAudio_createStreamBuilder(AAudioStreamBuilder** builder) {
    if (builder == nullptr) {
        return AAUDIO_ERROR_ILLEGAL_ARGUMENT;
    }
    *builder = new (std::nothrow) AAudioStreamBuilderStruct();
    return *builder == nullptr ? AAUDIO_ERROR_NO_MEMORY : AAUDIO_OK;
}

aaudio_result_t AAudioStreamBuilder_delete(AAudioStreamBuilder* builder) {
    delete builder;
    return AAUDIO_OK;
}

aaudio_result_t AAudioStreamBuilder_openStream(AAudioStreamBuilder*,
        AAudioStream** stream) {
    if (stream != nullptr) {
        *stream = nullptr;
    }
    return AAUDIO_ERROR_UNAVAILABLE;
}

void AAudioStreamBuilder_setDeviceId(AAudioStreamBuilder* builder, int32_t deviceId) {
    if (builder) builder->deviceId = deviceId;
}
void AAudioStreamBuilder_setSampleRate(AAudioStreamBuilder* builder, int32_t sampleRate) {
    if (builder) builder->sampleRate = sampleRate;
}
void AAudioStreamBuilder_setChannelCount(AAudioStreamBuilder* builder, int32_t channelCount) {
    if (builder) builder->channelCount = channelCount;
}
void AAudioStreamBuilder_setSamplesPerFrame(AAudioStreamBuilder* builder, int32_t n) {
    if (builder) builder->channelCount = n;
}
void AAudioStreamBuilder_setChannelMask(AAudioStreamBuilder* builder,
        aaudio_channel_mask_t channelMask) {
    if (builder) builder->channelMask = channelMask;
}
void AAudioStreamBuilder_setFormat(AAudioStreamBuilder* builder, aaudio_format_t format) {
    if (builder) builder->format = format;
}
void AAudioStreamBuilder_setDirection(AAudioStreamBuilder* builder,
        aaudio_direction_t direction) {
    if (builder) builder->direction = direction;
}
void AAudioStreamBuilder_setSharingMode(AAudioStreamBuilder* builder,
        aaudio_sharing_mode_t sharingMode) {
    if (builder) builder->sharingMode = sharingMode;
}
void AAudioStreamBuilder_setPerformanceMode(AAudioStreamBuilder* builder,
        aaudio_performance_mode_t mode) {
    if (builder) builder->performanceMode = mode;
}
void AAudioStreamBuilder_setBufferCapacityInFrames(AAudioStreamBuilder* builder, int32_t n) {
    if (builder) builder->bufferCapacityInFrames = n;
}
void AAudioStreamBuilder_setUsage(AAudioStreamBuilder* builder, aaudio_usage_t usage) {
    if (builder) builder->usage = usage;
}
void AAudioStreamBuilder_setContentType(AAudioStreamBuilder* builder,
        aaudio_content_type_t contentType) {
    if (builder) builder->contentType = contentType;
}
void AAudioStreamBuilder_setInputPreset(AAudioStreamBuilder* builder,
        aaudio_input_preset_t preset) {
    if (builder) builder->inputPreset = preset;
}
void AAudioStreamBuilder_setAllowedCapturePolicy(AAudioStreamBuilder* builder,
        aaudio_allowed_capture_policy_t policy) {
    if (builder) builder->allowedCapturePolicy = policy;
}
void AAudioStreamBuilder_setSessionId(AAudioStreamBuilder* builder,
        aaudio_session_id_t sessionId) {
    if (builder) builder->sessionId = sessionId;
}
void AAudioStreamBuilder_setFramesPerDataCallback(AAudioStreamBuilder* builder, int32_t n) {
    if (builder) builder->framesPerDataCallback = n;
}
void AAudioStreamBuilder_setDataCallback(AAudioStreamBuilder* builder,
        AAudioStream_dataCallback callback, void* userData) {
    if (builder) {
        builder->dataCallback = callback;
        builder->dataCallbackUserData = userData;
    }
}
void AAudioStreamBuilder_setErrorCallback(AAudioStreamBuilder* builder,
        AAudioStream_errorCallback callback, void* userData) {
    if (builder) {
        builder->errorCallback = callback;
        builder->errorCallbackUserData = userData;
    }
}

aaudio_result_t AAudioStream_close(AAudioStream* stream) {
    delete stream;
    return AAUDIO_OK;
}
aaudio_format_t AAudioStream_getFormat(AAudioStream* stream) {
    return stream ? stream->format : AAUDIO_FORMAT_UNSPECIFIED;
}
int32_t AAudioStream_getFramesPerBurst(AAudioStream* stream) {
    (void)stream;
    return 192;
}
int64_t AAudioStream_getFramesRead(AAudioStream* stream) {
    return stream ? stream->framesRead : 0;
}
int64_t AAudioStream_getFramesWritten(AAudioStream* stream) {
    return stream ? stream->framesWritten : 0;
}
aaudio_result_t AAudioStream_getTimestamp(AAudioStream*, clockid_t,
        int64_t* framePosition, int64_t* timeNanoseconds) {
    if (framePosition) *framePosition = 0;
    if (timeNanoseconds) *timeNanoseconds = 0;
    return AAUDIO_ERROR_UNAVAILABLE;
}
aaudio_result_t AAudioStream_requestStart(AAudioStream*) {
    return AAUDIO_ERROR_UNAVAILABLE;
}
aaudio_result_t AAudioStream_requestStop(AAudioStream*) {
    return AAUDIO_OK;
}
int32_t AAudioStream_setBufferSizeInFrames(AAudioStream*, int32_t) {
    return AAUDIO_ERROR_UNAVAILABLE;
}
aaudio_result_t AAudioStream_waitForStateChange(AAudioStream*,
        aaudio_stream_state_t currentState, aaudio_stream_state_t* nextState,
        int64_t timeoutNanoseconds) {
    (void)timeoutNanoseconds;
    if (nextState) *nextState = currentState;
    return AAUDIO_ERROR_TIMEOUT;
}

}  // extern "C"
