/*
 * The C surface the iOS app reaches through Kotlin/Native cinterop.
 *
 * Decoding is librempeg (libavformat + libavcodec), built by
 * native/ffmpeg/build-ios.sh into librechordnative.a together with this
 * wrapper. Every call is safe from any one thread at a time per handle.
 *
 * Copyright (C) 2026 the ReChord authors.
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation, either version 3 of the License, or (at your option)
 * any later version. It is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General
 * Public License for more details: <https://www.gnu.org/licenses/>.
 */
#ifndef RECHORD_NATIVE_H
#define RECHORD_NATIVE_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct rc_decoder rc_decoder;

/** What a file holds, as opened. */
typedef struct {
    /** The source's own rate; samples come out at this rate. */
    int sample_rate;
    /** Channels as decoded: 1 or 2 (more are mixed down to 2). */
    int channels;
    /** The source's channel count before any mixdown. */
    int source_channels;
    /** Source sample depth where the format states one (FLAC, ALAC, PCM); 0 for lossy. */
    int bits;
    /** Duration in frames at sample_rate; 0 when the container does not say. */
    int64_t frames;
    /** Average bit rate in bits per second, 0 when unknown. */
    int64_t bit_rate;
    /** Short codec name, e.g. "opus", "flac", "aac". */
    char codec[32];
} rc_info;

/**
 * Opens [path] for decoding. [mono] mixes everything down to one channel
 * (the analyser's input). Returns NULL on failure with a reason in [error].
 */
rc_decoder *rc_decoder_open(const char *path, int mono, char *error, int error_size);

void rc_decoder_info(const rc_decoder *decoder, rc_info *info);

/** rc_decoder_read: a seek is still being worked toward; call again (nothing is lost). */
#define RC_PENDING (-0x52435057)

/**
 * Up to [max_frames] interleaved float frames into [out]. Returns the frames
 * written, 0 at the end, RC_PENDING when a seek needs another call to get
 * there (each call's work is bounded), or a negative AVERROR.
 */
int rc_decoder_read(rc_decoder *decoder, float *out, int max_frames);

/**
 * Does the work of a seek (bounded, as a read) until its first frames are decoded and waiting,
 * without handing them out: 0 when ready (or at the end), RC_PENDING when there is more to do,
 * negative on an error.
 */
int rc_decoder_prepare(rc_decoder *decoder);

/** Moves to [frame] (at sample_rate), sample-exact. 0 on success. */
int rc_decoder_seek(rc_decoder *decoder, int64_t frame);

/** A metadata tag ("title", "artist", "album", ...), or NULL. Owned by the decoder. */
const char *rc_decoder_tag(const rc_decoder *decoder, const char *key);

/** The embedded cover's bytes, or 0 when there is none. Owned by the decoder. */
int rc_decoder_artwork(const rc_decoder *decoder, const uint8_t **data);

void rc_decoder_close(rc_decoder *decoder);

/** Re-seeks made since the last rc_decoder_seek because the file landed after its target. */
int rc_decoder_reseeks(const rc_decoder *decoder);

/** Seeks count samples forward from known points (a variable-bitrate MP3 with no index). */
int rc_decoder_linear(const rc_decoder *decoder);

/* ---- The Automix analyser (native/analyzer) ---- */

/**
 * Tempo, key, structure and mix points of mono [samples] at [sample_rate]
 * (which must be rc_analysis_rate()), as the JSON TrackFeatures parses.
 * NULL on failure; free with rc_free.
 */
char *rc_analyze(const float *samples, int64_t count, double sample_rate, double duration);

/**
 * A mono sample buffer owned here, for the analyser to read without a copy: reserved for
 * [capacity] samples (pages are committed only as they are written), filled through
 * rc_samples_append, analysed by rc_samples_analyze. NULL if it cannot be reserved.
 */
typedef struct rc_samples rc_samples;
rc_samples *rc_samples_new(int64_t capacity);
/** Appends [count] samples; 0 when that would pass the capacity (nothing is appended then). */
int rc_samples_append(rc_samples *buffer, const float *samples, int64_t count);
int64_t rc_samples_count(const rc_samples *buffer);
/** rc_analyze over the buffer, in place. Free the result with rc_free. */
char *rc_samples_analyze(rc_samples *buffer, double sample_rate, double duration);
void rc_samples_free(rc_samples *buffer);

/** The one rate rc_analyze accepts. */
double rc_analysis_rate(void);

/**
 * Mono [samples] converted to [output_rate] (windowed sinc). Free with rc_free. NULL with
 * *produced 0 when the input was too short to give any output; NULL with *produced -1 on failure.
 */
float *rc_resample(const float *samples, int64_t count, double input_rate, double output_rate, int64_t *produced);

void rc_free(void *memory);

#ifdef __cplusplus
}
#endif

#endif
