// Bit-perfect CoreAudio output for the macOS desktop player.
//
// The macOS counterpart of the WASAPI sink in window/window_jni.cpp, behind
// DesktopMacAudio. One output stream at a time, driven by the BitChord-Audio
// thread. Unlike Java Sound it puts the device at the track's own sample rate,
// sets the physical format Kotlin chose (DesktopMacAudio.chooseFormat), can
// take the device exclusively (hog mode), and writes through a raw IOProc —
// not AUHAL, which adds its own converter.
//
// Samples arrive as float32. Decoded integer sources up to 24 bits are exact in
// float32, and at unity gain they are copied untouched, so the HAL's float to
// integer conversion at the driver hands the DAC the source's own integers.
//
// Threads: every control call comes from BitChord-Audio and holds g_mutex. The
// IOProc (CoreAudio's real-time thread) takes nothing but atomics. The UI
// thread reads the device name and state under g_info_mutex only, so it never
// waits on a rate change. Property listeners set flags; device-list changes are
// passed to Kotlin from a private serial queue.

#import <CoreAudio/CoreAudio.h>
#import <CoreFoundation/CoreFoundation.h>
#include <dispatch/dispatch.h>
#include <jni.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

static pthread_mutex_t g_mutex = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t g_info_mutex = PTHREAD_MUTEX_INITIALIZER;

static AudioObjectID g_device = kAudioObjectUnknown;
static AudioStreamID g_stream = kAudioObjectUnknown;
static AudioDeviceIOProcID g_proc = NULL;
static int g_want_blank = 0;          // the selection follows the system default
static int g_exclusive = 0;           // asked for hog mode
static int g_hog_ours = 0;            // hog mode actually held by this process
static int g_started = 0;             // playback wants the device running
static int g_released = 0;            // idle release: device and hog given back, ring kept
static int g_rate = 0;
static int g_channels = 0;
static AudioStreamBasicDescription g_physical;

// Single producer (BitChord-Audio), single consumer (IOProc). Positions are frames, never wrapped.
static float *g_ring = NULL;
static uint64_t g_ring_frames = 0;
static int g_ring_channels = 0;
static _Atomic uint64_t g_write_pos = 0;
static _Atomic uint64_t g_read_pos = 0;
static _Atomic uint64_t g_played = 0;
static _Atomic int g_lead_in = 0;
static _Atomic int g_draining = 0;
static _Atomic int g_underruns = 0;

static _Atomic int g_dead = 0;        // the open device went away
static _Atomic int g_reroute = 0;     // the system default moved while following it

// Kotlin passes the lead-in for an open; a resume after an idle release uses this.
#define LEAD_IN_AFTER_RELEASE_MS 500

static char g_error[256];
static char g_name[256];              // under g_info_mutex
static int g_state[7];                // under g_info_mutex; see nativeState

static JavaVM *g_vm;
static jclass g_class;
static jmethodID g_on_devices_changed;
static dispatch_queue_t g_queue;
static int g_watching = 0;

// ---- small property helpers ------------------------------------------------

static AudioObjectPropertyAddress address(AudioObjectPropertySelector selector, AudioObjectPropertyScope scope) {
    AudioObjectPropertyAddress result = {selector, scope, kAudioObjectPropertyElementMain};
    return result;
}

static OSStatus get_property(AudioObjectID object, AudioObjectPropertySelector selector,
                             AudioObjectPropertyScope scope, UInt32 size, void *out) {
    AudioObjectPropertyAddress where = address(selector, scope);
    return AudioObjectGetPropertyData(object, &where, 0, NULL, &size, out);
}

static OSStatus set_property(AudioObjectID object, AudioObjectPropertySelector selector,
                             AudioObjectPropertyScope scope, UInt32 size, const void *value) {
    AudioObjectPropertyAddress where = address(selector, scope);
    return AudioObjectSetPropertyData(object, &where, 0, NULL, size, value);
}

/** A variable-length property, malloc'd; the caller frees it. */
static void *copy_property(AudioObjectID object, AudioObjectPropertySelector selector,
                           AudioObjectPropertyScope scope, UInt32 *size_out) {
    AudioObjectPropertyAddress where = address(selector, scope);
    UInt32 size = 0;
    if (AudioObjectGetPropertyDataSize(object, &where, 0, NULL, &size) != noErr || size == 0) return NULL;
    void *data = malloc(size);
    if (data == NULL) return NULL;
    if (AudioObjectGetPropertyData(object, &where, 0, NULL, &size, data) != noErr) {
        free(data);
        return NULL;
    }
    *size_out = size;
    return data;
}

static void fail(const char *what, OSStatus status) {
    snprintf(g_error, sizeof g_error, "%s (%d)", what, (int)status);
}

static int cf_equals(CFStringRef value, const char *wanted) {
    if (value == NULL) return 0;
    char buffer[512];
    if (!CFStringGetCString(value, buffer, sizeof buffer, kCFStringEncodingUTF8)) return 0;
    return strcmp(buffer, wanted) == 0;
}

static CFStringRef copy_string(AudioObjectID object, AudioObjectPropertySelector selector) {
    CFStringRef value = NULL;
    if (get_property(object, selector, kAudioObjectPropertyScopeGlobal, sizeof value, &value) != noErr) return NULL;
    return value;
}

static AudioStreamID first_output_stream(AudioObjectID device) {
    UInt32 size = 0;
    AudioStreamID *streams = copy_property(device, kAudioDevicePropertyStreams, kAudioObjectPropertyScopeOutput, &size);
    if (streams == NULL) return kAudioObjectUnknown;
    AudioStreamID first = size >= sizeof(AudioStreamID) ? streams[0] : kAudioObjectUnknown;
    free(streams);
    return first;
}

/** blank → the system's default output; otherwise a device UID, else a device name (Java Sound's mixer name). */
static AudioObjectID resolve_device(const char *wanted) {
    if (wanted == NULL || wanted[0] == '\0') {
        // A device held in hog mode stops being the system default while it is held; following the
        // default would then lose it. Held, it stays the default as far as this process goes.
        if (g_hog_ours && g_device != kAudioObjectUnknown) return g_device;
        AudioObjectID device = kAudioObjectUnknown;
        get_property(kAudioObjectSystemObject, kAudioHardwarePropertyDefaultOutputDevice,
                     kAudioObjectPropertyScopeGlobal, sizeof device, &device);
        // Just after hog mode is given back, macOS briefly reports no default at all.
        if (device == kAudioObjectUnknown && g_proc != NULL) return g_device;
        return device;
    }
    UInt32 size = 0;
    AudioObjectID *devices = copy_property(kAudioObjectSystemObject, kAudioHardwarePropertyDevices,
                                           kAudioObjectPropertyScopeGlobal, &size);
    if (devices == NULL) return kAudioObjectUnknown;
    AudioObjectID found = kAudioObjectUnknown;
    UInt32 count = size / sizeof(AudioObjectID);
    for (int pass = 0; pass < 2 && found == kAudioObjectUnknown; pass++) {
        for (UInt32 index = 0; index < count; index++) {
            if (first_output_stream(devices[index]) == kAudioObjectUnknown) continue;
            CFStringRef value = copy_string(devices[index], pass == 0 ? kAudioDevicePropertyDeviceUID : kAudioObjectPropertyName);
            int match = cf_equals(value, wanted);
            if (value != NULL) CFRelease(value);
            if (match) {
                found = devices[index];
                break;
            }
        }
    }
    free(devices);
    return found;
}

static int rate_offered(AudioObjectID device, int rate) {
    UInt32 size = 0;
    AudioValueRange *ranges = copy_property(device, kAudioDevicePropertyAvailableNominalSampleRates,
                                            kAudioObjectPropertyScopeGlobal, &size);
    if (ranges == NULL) return 0;
    int offered = 0;
    for (UInt32 index = 0; index < size / sizeof(AudioValueRange); index++) {
        if (rate >= ranges[index].mMinimum - 0.5 && rate <= ranges[index].mMaximum + 0.5) offered = 1;
    }
    free(ranges);
    return offered;
}

/** Mixable linear PCM physical formats of [stream] that can run at [rate]; malloc'd. */
static AudioStreamRangedDescription *formats_at(AudioStreamID stream, int rate, UInt32 *count) {
    UInt32 size = 0;
    AudioStreamRangedDescription *all = copy_property(stream, kAudioStreamPropertyAvailablePhysicalFormats,
                                                      kAudioObjectPropertyScopeGlobal, &size);
    *count = 0;
    if (all == NULL) return NULL;
    UInt32 total = size / sizeof(AudioStreamRangedDescription);
    UInt32 kept = 0;
    for (UInt32 index = 0; index < total; index++) {
        AudioStreamBasicDescription *format = &all[index].mFormat;
        int fits = format->mSampleRate == kAudioStreamAnyRate
            ? rate >= all[index].mSampleRateRange.mMinimum - 0.5 && rate <= all[index].mSampleRateRange.mMaximum + 0.5
            : (int)(format->mSampleRate + 0.5) == rate;
        // ponytail: non-mixable ("integer mode") formats are skipped; float32 at unity is already exact for <= 24 bits.
        if (format->mFormatID != kAudioFormatLinearPCM || !fits ||
            (format->mFormatFlags & kAudioFormatFlagIsNonMixable) != 0) continue;
        all[kept++] = all[index];
    }
    *count = kept;
    return all;
}

static int is_float(const AudioStreamBasicDescription *format) {
    return (format->mFormatFlags & kAudioFormatFlagIsFloat) != 0;
}

// ---- state for the UI thread -----------------------------------------------

static void publish_info(void) {
    Float64 nominal = 0;
    UInt32 transport = 0;
    if (g_device != kAudioObjectUnknown) {
        get_property(g_device, kAudioDevicePropertyNominalSampleRate, kAudioObjectPropertyScopeGlobal, sizeof nominal, &nominal);
        get_property(g_device, kAudioDevicePropertyTransportType, kAudioObjectPropertyScopeGlobal, sizeof transport, &transport);
    }
    char name[256] = "";
    CFStringRef value = g_device != kAudioObjectUnknown ? copy_string(g_device, kAudioObjectPropertyName) : NULL;
    if (value != NULL) {
        CFStringGetCString(value, name, sizeof name, kCFStringEncodingUTF8);
        CFRelease(value);
    }
    pthread_mutex_lock(&g_info_mutex);
    strlcpy(g_name, name, sizeof g_name);
    g_state[0] = (int)(nominal + 0.5);
    g_state[1] = g_proc != NULL ? (int)g_physical.mBitsPerChannel : 0;
    g_state[2] = g_proc != NULL && is_float(&g_physical);
    g_state[3] = g_hog_ours;
    g_state[4] = (int)transport;
    g_state[5] = atomic_load(&g_underruns);
    g_state[6] = g_proc != NULL ? (int)g_physical.mChannelsPerFrame : 0;
    pthread_mutex_unlock(&g_info_mutex);
}

// ---- listeners ---------------------------------------------------------------

static void call_devices_changed(void) {
    JavaVM *vm = g_vm;
    if (vm == NULL || g_class == NULL) return;
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_8) != JNI_OK &&
        (*vm)->AttachCurrentThreadAsDaemon(vm, (void **)&env, NULL) != JNI_OK) return;
    (*env)->CallStaticVoidMethod(env, g_class, g_on_devices_changed);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
}

static OSStatus on_system_change(AudioObjectID object, UInt32 count,
                                 const AudioObjectPropertyAddress *addresses, void *context) {
    for (UInt32 index = 0; index < count; index++) {
        if (addresses[index].mSelector == kAudioHardwarePropertyDefaultOutputDevice) {
            // Read without the lock: a stale answer only costs one extra reopen.
            // Taking hog mode itself moves the default away; only a move the listener made counts.
            if (g_want_blank && g_proc != NULL && !g_hog_ours) atomic_store(&g_reroute, 1);
        } else if (addresses[index].mSelector == kAudioHardwarePropertyDevices) {
            dispatch_async(g_queue, ^{ call_devices_changed(); });
        }
    }
    return noErr;
}

static OSStatus on_device_alive(AudioObjectID object, UInt32 count,
                                const AudioObjectPropertyAddress *addresses, void *context) {
    UInt32 alive = 1;
    if (get_property(object, kAudioDevicePropertyDeviceIsAlive, kAudioObjectPropertyScopeGlobal, sizeof alive, &alive) != noErr ||
        alive == 0) {
        atomic_store(&g_dead, 1);
    }
    return noErr;
}

/** Once, from a Java thread: FindClass on another thread would see only the system loader. */
static int ensure_watching(JNIEnv *env) {
    if (g_watching) return 1;
    if ((*env)->GetJavaVM(env, &g_vm) != JNI_OK) return 0;
    jclass cls = (*env)->FindClass(env, "com/music/bitchord/desktop/DesktopMacAudio");
    if (cls == NULL) {
        (*env)->ExceptionClear(env);
        return 0;
    }
    g_on_devices_changed = (*env)->GetStaticMethodID(env, cls, "onDevicesChanged", "()V");
    if (g_on_devices_changed == NULL) {
        (*env)->ExceptionClear(env);
        return 0;
    }
    g_class = (*env)->NewGlobalRef(env, cls);
    g_queue = dispatch_queue_create("rechord.macaudio.listeners", DISPATCH_QUEUE_SERIAL);
    AudioObjectPropertyAddress devices = address(kAudioHardwarePropertyDevices, kAudioObjectPropertyScopeGlobal);
    AudioObjectPropertyAddress fallback = address(kAudioHardwarePropertyDefaultOutputDevice, kAudioObjectPropertyScopeGlobal);
    AudioObjectAddPropertyListener(kAudioObjectSystemObject, &devices, on_system_change, NULL);
    AudioObjectAddPropertyListener(kAudioObjectSystemObject, &fallback, on_system_change, NULL);
    g_watching = 1;
    return 1;
}

// ---- the real-time callback ----------------------------------------------------

static OSStatus render(AudioObjectID device, const AudioTimeStamp *now, const AudioBufferList *input,
                       const AudioTimeStamp *input_time, AudioBufferList *output,
                       const AudioTimeStamp *output_time, void *context) {
    for (UInt32 index = 1; index < output->mNumberBuffers; index++) {
        memset(output->mBuffers[index].mData, 0, output->mBuffers[index].mDataByteSize);
    }
    if (output->mNumberBuffers == 0) return noErr;
    AudioBuffer *buffer = &output->mBuffers[0];
    float *out = buffer->mData;
    const UInt32 device_channels = buffer->mNumberChannels > 0 ? buffer->mNumberChannels : 1;
    const UInt32 frames = buffer->mDataByteSize / (sizeof(float) * device_channels);
    const UInt32 channels = (UInt32)g_channels;
    UInt32 at = 0;

    // Lead-in: some DACs mute or click for a moment after a rate change; the music waits it out.
    int lead = atomic_load(&g_lead_in);
    if (lead > 0) {
        UInt32 quiet = (UInt32)lead < frames ? (UInt32)lead : frames;
        memset(out, 0, (size_t)quiet * device_channels * sizeof(float));
        atomic_store(&g_lead_in, lead - (int)quiet);
        at = quiet;
    }

    const uint64_t read = atomic_load_explicit(&g_read_pos, memory_order_relaxed);
    const uint64_t written = atomic_load_explicit(&g_write_pos, memory_order_acquire);
    const uint64_t available = written - read;
    const UInt32 wanted = frames - at;
    const UInt32 take = available < wanted ? (UInt32)available : wanted;
    for (UInt32 frame = 0; frame < take; frame++) {
        const float *source = g_ring + ((read + frame) % g_ring_frames) * channels;
        float *target = out + (size_t)(at + frame) * device_channels;
        for (UInt32 channel = 0; channel < device_channels; channel++) {
            // Mono goes to both sides of a stereo pair as the same samples; anything else is silent.
            target[channel] = channel < channels ? source[channel] : (channels == 1 && channel == 1 ? source[0] : 0.0f);
        }
    }
    if (take < wanted) {
        memset(out + (size_t)(at + take) * device_channels, 0, (size_t)(wanted - take) * device_channels * sizeof(float));
        if (!atomic_load(&g_draining) && take < wanted) atomic_fetch_add(&g_underruns, 1);
    }
    atomic_store_explicit(&g_read_pos, read + take, memory_order_release);
    atomic_fetch_add(&g_played, take);
    return noErr;
}

// ---- control, all under g_mutex ------------------------------------------------

/** Built-in outputs need no lead-in: they do not mute or click while their clock settles. */
static int lead_in_frames_locked(int lead_in_ms) {
    UInt32 transport = 0;
    get_property(g_device, kAudioDevicePropertyTransportType, kAudioObjectPropertyScopeGlobal, sizeof transport, &transport);
    if (transport == kAudioDeviceTransportTypeBuiltIn || lead_in_ms <= 0) return 0;
    return (int)((int64_t)g_rate * lead_in_ms / 1000);
}

static void stop_locked(void) {
    if (g_proc != NULL && g_device != kAudioObjectUnknown) AudioDeviceStop(g_device, g_proc);
}

static void release_hog_locked(void) {
    if (!g_hog_ours || g_device == kAudioObjectUnknown) return;
    pid_t owner = -1;
    get_property(g_device, kAudioDevicePropertyHogMode, kAudioObjectPropertyScopeGlobal, sizeof owner, &owner);
    // Setting the property toggles it: only set it while it is ours.
    if (owner == getpid()) set_property(g_device, kAudioDevicePropertyHogMode, kAudioObjectPropertyScopeGlobal, sizeof owner, &owner);
    g_hog_ours = 0;
}

static int take_hog_locked(void) {
    pid_t owner = -1;
    get_property(g_device, kAudioDevicePropertyHogMode, kAudioObjectPropertyScopeGlobal, sizeof owner, &owner);
    if (owner == getpid()) {
        g_hog_ours = 1;
        return 1;
    }
    if (owner != -1) {
        snprintf(g_error, sizeof g_error, "the device is held exclusively by another app (pid %d)", (int)owner);
        return 0;
    }
    pid_t value = getpid();
    OSStatus status = set_property(g_device, kAudioDevicePropertyHogMode, kAudioObjectPropertyScopeGlobal, sizeof value, &value);
    owner = -1;
    get_property(g_device, kAudioDevicePropertyHogMode, kAudioObjectPropertyScopeGlobal, sizeof owner, &owner);
    if (status != noErr || owner != getpid()) {
        fail("taking exclusive access failed", status);
        return 0;
    }
    g_hog_ours = 1;
    return 1;
}

static void close_locked(void) {
    stop_locked();
    if (g_proc != NULL && g_device != kAudioObjectUnknown) AudioDeviceDestroyIOProcID(g_device, g_proc);
    g_proc = NULL;
    release_hog_locked();
    if (g_device != kAudioObjectUnknown) {
        AudioObjectPropertyAddress alive = address(kAudioDevicePropertyDeviceIsAlive, kAudioObjectPropertyScopeGlobal);
        AudioObjectRemovePropertyListener(g_device, &alive, on_device_alive, NULL);
    }
    g_device = kAudioObjectUnknown;
    g_stream = kAudioObjectUnknown;
    g_started = 0;
    g_released = 0;
    free(g_ring);
    g_ring = NULL;
    g_ring_frames = 0;
    g_ring_channels = 0;
    atomic_store(&g_dead, 0);
    atomic_store(&g_reroute, 0);
    atomic_store(&g_lead_in, 0);
}

/**
 * Puts [g_device] at [g_rate] with the physical format (bits, float, channels) and float32 as the
 * format this process writes. Fails rather than settling for anything else.
 */
static int apply_format_locked(int bits, int floating, int device_channels) {
    Float64 nominal = 0;
    get_property(g_device, kAudioDevicePropertyNominalSampleRate, kAudioObjectPropertyScopeGlobal, sizeof nominal, &nominal);
    if ((int)(nominal + 0.5) != g_rate) {
        if (!rate_offered(g_device, g_rate)) {
            snprintf(g_error, sizeof g_error, "the device does not offer %d Hz", g_rate);
            return 0;
        }
        Float64 wanted = g_rate;
        OSStatus status = set_property(g_device, kAudioDevicePropertyNominalSampleRate, kAudioObjectPropertyScopeGlobal, sizeof wanted, &wanted);
        if (status != noErr) {
            fail("setting the sample rate failed", status);
            return 0;
        }
        // ponytail: polled read-back; a listener and semaphore if 10 ms steps ever prove too coarse.
        for (int waited = 0; waited < 1500; waited += 10) {
            get_property(g_device, kAudioDevicePropertyNominalSampleRate, kAudioObjectPropertyScopeGlobal, sizeof nominal, &nominal);
            if ((int)(nominal + 0.5) == g_rate) break;
            usleep(10000);
        }
        if ((int)(nominal + 0.5) != g_rate) {
            snprintf(g_error, sizeof g_error, "the device stayed at %d Hz", (int)(nominal + 0.5));
            return 0;
        }
    }

    UInt32 count = 0;
    AudioStreamRangedDescription *formats = formats_at(g_stream, g_rate, &count);
    AudioStreamBasicDescription chosen;
    int found = 0;
    for (UInt32 index = 0; index < count && !found; index++) {
        const AudioStreamBasicDescription *format = &formats[index].mFormat;
        if ((int)format->mBitsPerChannel == bits && is_float(format) == floating &&
            (int)format->mChannelsPerFrame == device_channels) {
            chosen = *format;
            found = 1;
        }
    }
    free(formats);
    if (!found) {
        snprintf(g_error, sizeof g_error, "the device has no %d-bit %s format at %d Hz", bits, floating ? "float" : "integer", g_rate);
        return 0;
    }
    chosen.mSampleRate = g_rate;
    OSStatus status = set_property(g_stream, kAudioStreamPropertyPhysicalFormat, kAudioObjectPropertyScopeGlobal, sizeof chosen, &chosen);
    AudioStreamBasicDescription now;
    // Some drivers apply a format change asynchronously; read back until it shows, up to 500 ms.
    for (int waited = 0; waited <= 500; waited += 10) {
        memset(&now, 0, sizeof now);
        get_property(g_stream, kAudioStreamPropertyPhysicalFormat, kAudioObjectPropertyScopeGlobal, sizeof now, &now);
        if (status != noErr || (now.mBitsPerChannel == chosen.mBitsPerChannel && is_float(&now) == floating &&
                                (int)(now.mSampleRate + 0.5) == g_rate)) break;
        usleep(10000);
    }
    if (status != noErr || (int)(now.mSampleRate + 0.5) != g_rate || now.mBitsPerChannel != chosen.mBitsPerChannel ||
        is_float(&now) != floating) {
        fail("setting the device format failed", status);
        return 0;
    }
    g_physical = now;

    AudioStreamBasicDescription client;
    memset(&client, 0, sizeof client);
    client.mSampleRate = g_rate;
    client.mFormatID = kAudioFormatLinearPCM;
    client.mFormatFlags = kAudioFormatFlagIsFloat | kAudioFormatFlagIsPacked;
    client.mBitsPerChannel = 32;
    client.mChannelsPerFrame = now.mChannelsPerFrame;
    client.mFramesPerPacket = 1;
    client.mBytesPerFrame = 4 * now.mChannelsPerFrame;
    client.mBytesPerPacket = client.mBytesPerFrame;
    status = set_property(g_stream, kAudioStreamPropertyVirtualFormat, kAudioObjectPropertyScopeGlobal, sizeof client, &client);
    if (status != noErr) {
        fail("setting the float32 client format failed", status);
        return 0;
    }
    return 1;
}

static int open_locked(const char *wanted, int rate, int channels, int bits, int floating, int device_channels,
                       int exclusive, int lead_in_ms) {
    g_error[0] = '\0';
    AudioObjectID device = resolve_device(wanted);
    if (device == kAudioObjectUnknown) {
        snprintf(g_error, sizeof g_error, "the chosen output device is not connected");
        return 0;
    }
    AudioStreamID stream = first_output_stream(device);
    if (stream == kAudioObjectUnknown) {
        snprintf(g_error, sizeof g_error, "the device has no output stream");
        return 0;
    }
    const int retune = g_proc != NULL && device == g_device && exclusive == g_exclusive && !atomic_load(&g_dead);
    if (retune) {
        stop_locked();
        // An idle release gave hog mode back; a retune before resuming takes it again.
        if (exclusive && !g_hog_ours && !take_hog_locked()) {
            close_locked();
            return 0;
        }
    } else {
        close_locked();
        g_device = device;
        g_stream = stream;
        AudioObjectPropertyAddress alive = address(kAudioDevicePropertyDeviceIsAlive, kAudioObjectPropertyScopeGlobal);
        AudioObjectAddPropertyListener(g_device, &alive, on_device_alive, NULL);
        if (exclusive && !take_hog_locked()) {
            close_locked();
            return 0;
        }
    }
    g_want_blank = wanted == NULL || wanted[0] == '\0';
    g_exclusive = exclusive;
    const int previous_rate = g_rate;
    g_rate = rate;
    g_channels = channels;
    if (!apply_format_locked(bits, floating, device_channels)) {
        close_locked();
        return 0;
    }

    const uint64_t frames = (uint64_t)rate / 4;
    if (g_ring == NULL || g_ring_frames != frames || g_ring_channels != channels) {
        free(g_ring);
        g_ring = calloc((size_t)frames * (size_t)channels, sizeof(float));
        if (g_ring == NULL) {
            snprintf(g_error, sizeof g_error, "out of memory for the output buffer");
            close_locked();
            return 0;
        }
        g_ring_frames = frames;
        g_ring_channels = channels;
    }
    atomic_store(&g_read_pos, atomic_load(&g_write_pos));
    atomic_store(&g_underruns, 0);
    atomic_store(&g_reroute, 0);
    if (!retune || previous_rate != rate) atomic_store(&g_lead_in, lead_in_frames_locked(lead_in_ms));

    if (g_proc == NULL) {
        OSStatus status = AudioDeviceCreateIOProcID(g_device, render, NULL, &g_proc);
        if (status != noErr) {
            g_proc = NULL;
            fail("creating the output callback failed", status);
            close_locked();
            return 0;
        }
    }
    OSStatus status = AudioDeviceStart(g_device, g_proc);
    if (status != noErr) {
        fail("starting the device failed", status);
        close_locked();
        return 0;
    }
    g_started = 1;
    g_released = 0;
    return (int)(frames * (uint64_t)channels * sizeof(float));
}

// ---- JNI ---------------------------------------------------------------------

#define JNI_NAME(name) Java_com_music_bitchord_desktop_DesktopMacAudio_##name

JNIEXPORT jintArray JNICALL JNI_NAME(nativeFormats)(JNIEnv *env, jclass type, jstring device, jint rate) {
    ensure_watching(env);
    const char *wanted = (*env)->GetStringUTFChars(env, device, NULL);
    int values[192];
    int used = 0;
    pthread_mutex_lock(&g_mutex);
    AudioObjectID resolved = resolve_device(wanted);
    AudioStreamID stream = resolved != kAudioObjectUnknown ? first_output_stream(resolved) : kAudioObjectUnknown;
    if (stream != kAudioObjectUnknown && rate_offered(resolved, rate)) {
        UInt32 count = 0;
        AudioStreamRangedDescription *formats = formats_at(stream, rate, &count);
        for (UInt32 index = 0; index < count && used + 3 <= 192; index++) {
            values[used++] = (int)formats[index].mFormat.mBitsPerChannel;
            values[used++] = is_float(&formats[index].mFormat);
            values[used++] = (int)formats[index].mFormat.mChannelsPerFrame;
        }
        free(formats);
    }
    pthread_mutex_unlock(&g_mutex);
    (*env)->ReleaseStringUTFChars(env, device, wanted);
    jintArray result = (*env)->NewIntArray(env, used);
    if (result != NULL && used > 0) (*env)->SetIntArrayRegion(env, result, 0, used, values);
    return result;
}

JNIEXPORT jint JNICALL JNI_NAME(nativeOpen)(JNIEnv *env, jclass type, jstring device, jint rate, jint channels,
                                            jint bits, jboolean floating, jint device_channels,
                                            jboolean exclusive, jint lead_in_ms) {
    ensure_watching(env);
    if (rate <= 0 || channels <= 0 || bits <= 0 || device_channels < channels) return 0;
    const char *wanted = (*env)->GetStringUTFChars(env, device, NULL);
    pthread_mutex_lock(&g_mutex);
    int bytes = open_locked(wanted, rate, channels, bits, floating == JNI_TRUE, device_channels, exclusive == JNI_TRUE, lead_in_ms);
    publish_info();
    pthread_mutex_unlock(&g_mutex);
    (*env)->ReleaseStringUTFChars(env, device, wanted);
    return bytes;
}

/** Bytes accepted; -1 once the device is gone or the followed default moved, so Kotlin reopens. */
JNIEXPORT jint JNICALL JNI_NAME(nativeWrite)(JNIEnv *env, jclass type, jfloatArray samples, jint count, jfloat gain) {
    // No g_mutex: this thread is the only producer and the only one that changes the ring.
    if (g_ring == NULL || g_channels <= 0) return -1;
    if (atomic_load(&g_dead) || atomic_load(&g_reroute)) return -1;
    if (samples == NULL || count <= 0) return 0;
    const jsize length = (*env)->GetArrayLength(env, samples);
    if (count > length) count = length;
    jfloat *values = (*env)->GetFloatArrayElements(env, samples, NULL);
    if (values == NULL) return 0;
    const uint64_t channels = (uint64_t)g_channels;
    const uint64_t total = (uint64_t)count / channels;
    uint64_t done = 0;
    int waited = 0;
    while (done < total) {
        if (atomic_load(&g_dead) || atomic_load(&g_reroute)) break;
        const uint64_t written = atomic_load_explicit(&g_write_pos, memory_order_relaxed);
        const uint64_t read = atomic_load_explicit(&g_read_pos, memory_order_acquire);
        const uint64_t room = g_ring_frames - (written - read);
        if (room == 0) {
            // Paused or released: the device is not taking anything, so hand back what was taken.
            if (!g_started || g_released || waited > 2000) break;
            usleep(2000);
            waited += 2;
            continue;
        }
        waited = 0;
        const uint64_t frames = room < total - done ? room : total - done;
        for (uint64_t frame = 0; frame < frames; frame++) {
            float *target = g_ring + ((written + frame) % g_ring_frames) * channels;
            const float *source = values + (done + frame) * channels;
            if (gain == 1.0f) {
                memcpy(target, source, channels * sizeof(float));
            } else {
                for (uint64_t channel = 0; channel < channels; channel++) {
                    float value = source[channel] * gain;
                    target[channel] = value > 1.0f ? 1.0f : (value < -1.0f ? -1.0f : value);
                }
            }
        }
        atomic_store_explicit(&g_write_pos, written + frames, memory_order_release);
        done += frames;
    }
    (*env)->ReleaseFloatArrayElements(env, samples, values, JNI_ABORT);
    return (jint)(done * channels * sizeof(float));
}

JNIEXPORT jlong JNICALL JNI_NAME(nativeFramesPlayed)(JNIEnv *env, jclass type) {
    return (jlong)atomic_load(&g_played);
}

JNIEXPORT void JNICALL JNI_NAME(nativePause)(JNIEnv *env, jclass type) {
    pthread_mutex_lock(&g_mutex);
    if (g_started) {
        stop_locked();
        g_started = 0;
    }
    pthread_mutex_unlock(&g_mutex);
}

JNIEXPORT void JNICALL JNI_NAME(nativeResume)(JNIEnv *env, jclass type) {
    pthread_mutex_lock(&g_mutex);
    if (g_proc != NULL && (!g_started || g_released)) {
        if (g_released) {
            // Another app may have taken the device or moved its rate while it was given back.
            if ((g_exclusive && !take_hog_locked()) ||
                !apply_format_locked((int)g_physical.mBitsPerChannel, is_float(&g_physical), (int)g_physical.mChannelsPerFrame)) {
                atomic_store(&g_dead, 1);
            }
            atomic_store(&g_lead_in, lead_in_frames_locked(LEAD_IN_AFTER_RELEASE_MS));
            // Giving hog mode back made the device the default again; that was not a move to follow.
            atomic_store(&g_reroute, 0);
            g_released = 0;
        }
        if (!atomic_load(&g_dead)) {
            if (AudioDeviceStart(g_device, g_proc) == noErr) {
                g_started = 1;
            } else {
                // Written audio would otherwise pile up unplayed; Kotlin reopens on the next write.
                atomic_store(&g_dead, 1);
            }
        }
        publish_info();
    }
    pthread_mutex_unlock(&g_mutex);
}

JNIEXPORT void JNICALL JNI_NAME(nativeFlush)(JNIEnv *env, jclass type) {
    pthread_mutex_lock(&g_mutex);
    if (g_proc != NULL) {
        stop_locked();
        // The IOProc is stopped, so the consumer's position can be moved from here.
        atomic_store(&g_read_pos, atomic_load(&g_write_pos));
        if (g_started && !g_released && AudioDeviceStart(g_device, g_proc) != noErr) atomic_store(&g_dead, 1);
    }
    pthread_mutex_unlock(&g_mutex);
}

/** Waits until everything written has left the device, so the end of a track is not cut. */
JNIEXPORT void JNICALL JNI_NAME(nativeDrain)(JNIEnv *env, jclass type) {
    pthread_mutex_lock(&g_mutex);
    if (g_proc == NULL || !g_started || g_released) {
        pthread_mutex_unlock(&g_mutex);
        return;
    }
    atomic_store(&g_draining, 1);
    for (int waited = 0; waited < 2000 && !atomic_load(&g_dead); waited += 2) {
        if (atomic_load(&g_read_pos) == atomic_load(&g_write_pos)) break;
        usleep(2000);
    }
    // The last callback's audio is still in the device: its buffer, latency and safety offset.
    UInt32 buffer = 0, latency = 0, safety = 0;
    get_property(g_device, kAudioDevicePropertyBufferFrameSize, kAudioObjectPropertyScopeGlobal, sizeof buffer, &buffer);
    get_property(g_device, kAudioDevicePropertyLatency, kAudioObjectPropertyScopeOutput, sizeof latency, &latency);
    get_property(g_device, kAudioDevicePropertySafetyOffset, kAudioObjectPropertyScopeOutput, sizeof safety, &safety);
    if (g_rate > 0) usleep((useconds_t)((uint64_t)(buffer + latency + safety) * 1000000 / (uint64_t)g_rate) + 5000);
    atomic_store(&g_draining, 0);
    pthread_mutex_unlock(&g_mutex);
}

/** After a long pause: the device and exclusive access go back to everyone, the queue stays. */
JNIEXPORT void JNICALL JNI_NAME(nativeRelease)(JNIEnv *env, jclass type) {
    pthread_mutex_lock(&g_mutex);
    if (g_proc != NULL && !g_released) {
        stop_locked();
        release_hog_locked();
        g_released = 1;
        publish_info();
    }
    pthread_mutex_unlock(&g_mutex);
}

JNIEXPORT void JNICALL JNI_NAME(nativeClose)(JNIEnv *env, jclass type) {
    pthread_mutex_lock(&g_mutex);
    close_locked();
    publish_info();
    pthread_mutex_unlock(&g_mutex);
}

JNIEXPORT jstring JNICALL JNI_NAME(nativeDeviceName)(JNIEnv *env, jclass type) {
    pthread_mutex_lock(&g_info_mutex);
    jstring name = (*env)->NewStringUTF(env, g_name);
    pthread_mutex_unlock(&g_info_mutex);
    return name;
}

/** [nominal rate, device bits, device float, exclusive held, transport type, underruns, device channels]. */
JNIEXPORT jintArray JNICALL JNI_NAME(nativeState)(JNIEnv *env, jclass type) {
    int values[7];
    pthread_mutex_lock(&g_info_mutex);
    memcpy(values, g_state, sizeof values);
    pthread_mutex_unlock(&g_info_mutex);
    values[5] = atomic_load(&g_underruns);
    jintArray result = (*env)->NewIntArray(env, 7);
    if (result != NULL) (*env)->SetIntArrayRegion(env, result, 0, 7, values);
    return result;
}

JNIEXPORT jstring JNICALL JNI_NAME(nativeLastError)(JNIEnv *env, jclass type) {
    return (*env)->NewStringUTF(env, g_error);
}
