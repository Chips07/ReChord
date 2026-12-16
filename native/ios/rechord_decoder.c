/*
 * Whole-file audio decoding for the iOS app: librempeg demuxes and decodes,
 * this turns what comes out into interleaved float at the source's own rate,
 * mixed down to stereo (or mono for the analyser).
 *
 * No resampling here: librempeg has no libswresample. The player's output
 * follows the source rate, and the analyser has its own resampler.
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
#include "rechord_native.h"

#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/channel_layout.h>
#include <libavutil/common.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

/* Up to this many source channels are mixed; more is not a music file. */
#define MAX_CHANNELS 16
/* Corrupt packets skipped in a row before the file is called unreadable. */
#define MAX_BAD_PACKETS 500
/* Read errors (other than the end) skipped in a row before the rest of the file is given up. */
#define MAX_READ_ERRORS 32
/* Lossy codecs decode at least this far before a seek target (or the codec's own pre-roll, Opus's
 * 80 ms, when that is longer), so the first samples kept are settled. */
#define LOSSY_PREROLL_FRAMES 8192
/* MP3's bit reservoir reaches up to 511 bytes back, which at the lowest bitrates spans about
 * twenty frames: 32 of them before a seek target (a 32 kbps file needs 9 to settle). */
#define MP3_PREROLL_FRAMES (32 * 1152)
/* Re-seeks further back when a demuxer lands after the target. */
#define MAX_SEEK_RETRIES 3
/* Packets read (skipped or dropped) for a seek in one rc_decoder_read call before it hands back
 * RC_PENDING: the caller gets its thread back between chunks of a long seek. */
#define READ_BUDGET 4096
/* Packet sizes sampled at open to tell a constant-bitrate MP3 from a variable one. */
#define CBR_SAMPLE_PACKETS 64
/* And again at a third and two thirds of the file, so a constant intro (silence, a held loud
 * opening) does not pass for constant bitrate. */
#define CBR_SAMPLE_PACKETS_MID 32

struct rc_decoder {
    AVFormatContext *fmt;
    AVCodecContext *dec;
    AVPacket *pkt;
    AVFrame *frame;
    int stream;
    int rate;
    int out_channels;
    int64_t start_pts;
    int flushed;
    int bad_packets;
    int read_errors;
    /* The frame index of the next decoded sample, and whether it is known (not right after a seek). */
    int64_t position;
    int position_known;
    /* Frames decoded ahead of a seek target for this codec. */
    int64_t preroll;
    /* After a seek in a coarse-timestamp container: the first (maybe trimmed) frame was dropped. */
    int coarse_skipped;
    /* The container's timestamps after a jump are guesses (a variable-bitrate MP3 with no
     * Xing/VBRI index): positions are counted, never read off timestamps, and seeks go from a
     * point the count knows (the sparse index below, or the start), skipping packets by their
     * durations until close to the target. */
    int linear_seek;
    /* Linear mode: where the next packet read starts, while packet durations allow counting. */
    int64_t packet_sample;
    int packet_counting;
    /* Linear mode: (byte, sample) of a packet about every second, as far as decoding has been. */
    int64_t *index_pos;
    int64_t *index_sample;
    int index_count;
    int index_capacity;
    int64_t last_indexed;
    /* Linear mode: packets are being skipped toward a seek target, not decoded. */
    int skipping;
    /* Seek work left in this rc_decoder_read call. */
    int budget;
    /* Samples decoded since open, kept or dropped: what a seek cost. */
    int64_t decoded;
    /* Packets read since open (tests: what a seek cost in reading). */
    int64_t packets;
    /* Linear mode: the sample the decoder last started clean at (no bit reservoir before it). */
    int64_t clean_from;
#ifdef RECHORD_TESTS
    /* Tests: the first landing of each seek is put after its target, to exercise the re-seek. */
    int land_late;
#endif

    /* The mixdown for the layout last seen: weights[out][in]. */
    AVChannelLayout matrix_layout;
    float weights[2][MAX_CHANNELS];

    /* Converted samples not yet handed out. */
    float *pending;
    int pending_capacity;
    int pending_frames;
    int pending_at;

    /* After a seek: the frame to land on, -1 when not seeking. */
    int64_t seek_target;
    int seek_retries;
};

int rc_decoder_reseeks(const rc_decoder *d) {
    return d ? d->seek_retries : 0;
}

#ifdef RECHORD_TESTS
void rc_decoder_test_land_late(rc_decoder *d, int on) {
    if (d) d->land_late = on;
}

int64_t rc_decoder_test_decoded(const rc_decoder *d) {
    return d ? d->decoded : 0;
}

int64_t rc_decoder_test_packets(const rc_decoder *d) {
    return d ? d->packets : 0;
}

int64_t rc_decoder_test_clean_from(const rc_decoder *d) {
    return d ? d->clean_from : 0;
}
#endif

static void add_index(rc_decoder *d, int64_t pos, int64_t sample) {
    if (d->index_count == d->index_capacity) {
        int capacity = d->index_capacity ? d->index_capacity * 2 : 256;
        int64_t *p = realloc(d->index_pos, sizeof(int64_t) * (size_t)capacity);
        if (!p) return;
        d->index_pos = p;
        int64_t *q = realloc(d->index_sample, sizeof(int64_t) * (size_t)capacity);
        if (!q) return;
        d->index_sample = q;
        d->index_capacity = capacity;
    }
    d->index_pos[d->index_count] = pos;
    d->index_sample[d->index_count] = sample;
    d->index_count++;
    d->last_indexed = sample;
}

static int restart_counted(rc_decoder *d, int64_t pos, int64_t sample);

/* Linear mode: decoding starts again from the indexed point at or before [frame] less pre-roll,
 * else the start, and counts forward to [frame]. */
static int linear_from_index(rc_decoder *d, int64_t frame) {
    int64_t want = frame - d->preroll;
    int found = -1;
    for (int lo = 0, hi = d->index_count - 1; lo <= hi;) {
        int mid = (lo + hi) / 2;
        if (d->index_sample[mid] <= want) { found = mid; lo = mid + 1; } else hi = mid - 1;
    }
    int r = found >= 0 ? restart_counted(d, d->index_pos[found], d->index_sample[found]) : -1;
    if (r < 0) r = restart_counted(d, -1, 0);
    if (r < 0) return r;
    d->seek_target = frame;
    return 0;
}

/* An MP3 frame header's bitrate index and the frame's length in bytes, or 0 when [h] is not a
 * Layer III header. */
static int mp3_header(const uint8_t *h, int *bitrate_index, int *version) {
    static const int kbps[2][16] = {
        {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0},  /* MPEG-1 */
        {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0},      /* MPEG-2, 2.5 */
    };
    static const int rates[4][3] = {{11025, 12000, 8000}, {0, 0, 0}, {22050, 24000, 16000}, {44100, 48000, 32000}};
    if (h[0] != 0xFF || (h[1] & 0xE0) != 0xE0) return 0;
    int v = (h[1] >> 3) & 3, layer = (h[1] >> 1) & 3, b = h[2] >> 4, sr = (h[2] >> 2) & 3, pad = (h[2] >> 1) & 1;
    if (v == 1 || layer != 1 || b == 0 || b == 15 || sr == 3) return 0;
    int mpeg1 = v == 3;
    int size = (mpeg1 ? 144000 : 72000) * kbps[mpeg1 ? 0 : 1][b] / rates[v][sr] + pad;
    *bitrate_index = b;
    *version = v;
    return size;
}

#define MP3_PROBE_BYTES 65536

/* Bitrate indices of up to [count] consecutive frames from [offset] on, into [seen] (a bitmask);
 * a window starts only where a header is followed by another at its length (no false syncs).
 * [buffer] holds MP3_PROBE_BYTES. */
static int mp3_window(FILE *file, uint8_t *buffer, long offset, int count, unsigned *seen) {
    if (fseek(file, offset, SEEK_SET) != 0) return 0;
    size_t length = fread(buffer, 1, MP3_PROBE_BYTES, file);
    int frames = 0;
    for (size_t at = 0; at + 4 <= length && frames == 0; at++) {
        int b, v, b2, v2;
        int size = mp3_header(buffer + at, &b, &v);
        if (size <= 4 || at + size + 4 > length) continue;
        if (!mp3_header(buffer + at + size, &b2, &v2) || v2 != v) continue;
        /* Locked on: walk frame by frame. */
        size_t walk = at;
        while (frames < count && walk + 4 <= length) {
            int fb, fv;
            int fs = mp3_header(buffer + walk, &fb, &fv);
            if (fs <= 4 || fv != v) break;
            *seen |= 1u << fb;
            frames++;
            walk += (size_t)fs;
        }
    }
    return frames;
}

/* Whether a raw MP3 file without a Xing/VBRI header has frames of more than one bitrate: the
 * start of its audio and a third and two thirds through it, read straight from the file so the
 * demuxer (and its seek index) is untouched. A constant intro alone (silence, a held loud
 * opening) does not pass for CBR. */
static int mp3_varies(const char *path) {
    FILE *file = fopen(path, "rb");
    if (!file) return 1;
    uint8_t *buffer = malloc(MP3_PROBE_BYTES);
    if (!buffer) { fclose(file); return 1; }
    unsigned seen = 0;
    long size = 0, audio = 0;
    if (fseek(file, 0, SEEK_END) == 0) size = ftell(file);
    /* The audio starts past an ID3v2 tag, which cover art can make megabytes long. */
    uint8_t tag[10];
    if (fseek(file, 0, SEEK_SET) == 0 && fread(tag, 1, 10, file) == 10 && memcmp(tag, "ID3", 3) == 0) {
        audio = 10 + ((long)(tag[6] & 0x7F) << 21 | (long)(tag[7] & 0x7F) << 14 |
                      (long)(tag[8] & 0x7F) << 7 | (long)(tag[9] & 0x7F));
    }
    mp3_window(file, buffer, audio, CBR_SAMPLE_PACKETS, &seen);
    if (size > audio) {
        mp3_window(file, buffer, audio + (size - audio) / 3, CBR_SAMPLE_PACKETS_MID, &seen);
        mp3_window(file, buffer, audio + (size - audio) * 2 / 3, CBR_SAMPLE_PACKETS_MID, &seen);
    }
    free(buffer);
    fclose(file);
    /* More than one bitrate seen, or none found: counted (the safe way). */
    return seen == 0 || (seen & (seen - 1)) != 0;
}

/* Linear mode: decoding starts again at a known (byte, sample) point, or the start. */
static int restart_counted(rc_decoder *d, int64_t pos, int64_t sample) {
    int r = pos >= 0 ? av_seek_frame(d->fmt, d->stream, pos, AVSEEK_FLAG_BYTE)
                     : av_seek_frame(d->fmt, d->stream, d->start_pts, AVSEEK_FLAG_BACKWARD);
    if (r < 0) return r;
    avcodec_flush_buffers(d->dec);
    d->flushed = 0;
    d->bad_packets = 0;
    d->read_errors = 0;
    d->pending_frames = d->pending_at = 0;
    d->skipping = 0;
    d->position = d->packet_sample = d->clean_from = sample;
    d->position_known = 1;
    d->packet_counting = 1;
    return 0;
}

/* Puts the demuxer and decoder at or before [frame]; what was pending is dropped. */
static int seek_to(rc_decoder *d, int64_t frame) {
    /* Not clamped at 0: an AAC file's priming packet sits before it, and decoding it is what
     * makes the first real frame right. */
    AVStream *st = d->fmt->streams[d->stream];
    int64_t ts = d->start_pts + av_rescale_q(frame, (AVRational){1, d->rate}, st->time_base);
    int r = av_seek_frame(d->fmt, d->stream, ts, AVSEEK_FLAG_BACKWARD);
    if (r < 0) r = av_seek_frame(d->fmt, d->stream, ts, AVSEEK_FLAG_BACKWARD | AVSEEK_FLAG_ANY);
    /* Some demuxers (MP3) refuse anything before the start: the start, then. */
    if (r < 0 && frame < 0) return seek_to(d, 0);
    if (r < 0) return r;
    avcodec_flush_buffers(d->dec);
    d->flushed = 0;
    d->bad_packets = 0;
    d->read_errors = 0;
    d->pending_frames = d->pending_at = 0;
    d->position_known = 0;
    d->coarse_skipped = 0;
    return 0;
}

static void set_error(char *error, int size, const char *what, int code) {
    if (!error || size <= 0) return;
    if (code) {
        char reason[128];
        av_strerror(code, reason, sizeof reason);
        snprintf(error, (size_t)size, "%s: %s", what, reason);
    } else {
        snprintf(error, (size_t)size, "%s", what);
    }
}

/* Which side a channel belongs to: -1 left, 1 right, 0 centre, 2 dropped (LFE). */
static int side_of(enum AVChannel ch) {
    switch (ch) {
    case AV_CHAN_FRONT_LEFT: case AV_CHAN_FRONT_LEFT_OF_CENTER: case AV_CHAN_SIDE_LEFT:
    case AV_CHAN_BACK_LEFT: case AV_CHAN_TOP_FRONT_LEFT: case AV_CHAN_TOP_BACK_LEFT:
    case AV_CHAN_WIDE_LEFT: case AV_CHAN_SURROUND_DIRECT_LEFT: case AV_CHAN_TOP_SIDE_LEFT:
    case AV_CHAN_BOTTOM_FRONT_LEFT: case AV_CHAN_STEREO_LEFT:
        return -1;
    case AV_CHAN_FRONT_RIGHT: case AV_CHAN_FRONT_RIGHT_OF_CENTER: case AV_CHAN_SIDE_RIGHT:
    case AV_CHAN_BACK_RIGHT: case AV_CHAN_TOP_FRONT_RIGHT: case AV_CHAN_TOP_BACK_RIGHT:
    case AV_CHAN_WIDE_RIGHT: case AV_CHAN_SURROUND_DIRECT_RIGHT: case AV_CHAN_TOP_SIDE_RIGHT:
    case AV_CHAN_BOTTOM_FRONT_RIGHT: case AV_CHAN_STEREO_RIGHT:
        return 1;
    case AV_CHAN_LOW_FREQUENCY: case AV_CHAN_LOW_FREQUENCY_2:
        return 2;
    default:
        return 0;
    }
}

/* Weights for [layout]: front pairs at 1, everything else at -3 dB, LFE dropped, then scaled so a
 * full-scale signal on every channel cannot pass full scale. */
static void build_matrix(rc_decoder *d, const AVChannelLayout *layout) {
    int n = layout->nb_channels;
    if (n > MAX_CHANNELS) n = MAX_CHANNELS;
    memset(d->weights, 0, sizeof d->weights);
    const float minus3 = 0.70710678f;
    for (int c = 0; c < n; c++) {
        int side;
        float w = 1.0f;
        if (layout->order == AV_CHANNEL_ORDER_UNSPEC) {
            side = n == 1 ? 0 : (c % 2 == 0 ? -1 : 1);
        } else {
            enum AVChannel ch = av_channel_layout_channel_from_index(layout, (unsigned)c);
            side = side_of(ch);
            if (ch != AV_CHAN_FRONT_LEFT && ch != AV_CHAN_FRONT_RIGHT &&
                ch != AV_CHAN_STEREO_LEFT && ch != AV_CHAN_STEREO_RIGHT && n > 2) w = minus3;
            if (n == 1) w = 1.0f;
        }
        if (side == 2) continue;
        if (d->out_channels == 1) {
            d->weights[0][c] = w;
        } else if (side < 0) {
            d->weights[0][c] = w;
        } else if (side > 0) {
            d->weights[1][c] = w;
        } else {
            /* A lone mono channel goes to both sides whole; a centre among others at -3 dB. */
            float centre = n == 1 ? 1.0f : minus3;
            d->weights[0][c] = centre;
            d->weights[1][c] = centre;
        }
    }
    for (int o = 0; o < d->out_channels; o++) {
        float sum = 0;
        for (int c = 0; c < n; c++) sum += d->weights[o][c];
        if (sum > 1.0f) for (int c = 0; c < n; c++) d->weights[o][c] /= sum;
    }
    av_channel_layout_uninit(&d->matrix_layout);
    av_channel_layout_copy(&d->matrix_layout, layout);
}

static inline float sample_at(const AVFrame *f, int planar, int bytes, enum AVSampleFormat packed,
                              int channels, int c, int i) {
    const uint8_t *p = planar ? f->extended_data[c] + (size_t)i * bytes
                              : f->extended_data[0] + ((size_t)i * channels + c) * bytes;
    switch (packed) {
    case AV_SAMPLE_FMT_U8: return (*p - 128) / 128.0f;
    case AV_SAMPLE_FMT_S16: return *(const int16_t *)p / 32768.0f;
    case AV_SAMPLE_FMT_S32: return (float)(*(const int32_t *)p / 2147483648.0);
    case AV_SAMPLE_FMT_S64: return (float)(*(const int64_t *)p / 9223372036854775808.0);
    case AV_SAMPLE_FMT_FLT: return *(const float *)p;
    case AV_SAMPLE_FMT_DBL: return (float)*(const double *)p;
    default: return 0;
    }
}

/* Mixes the decoded frame into [pending]. Returns 0 when the frame was dropped (before a seek
 * target), 1 when there are samples, negative on failure. */
static int take_frame(rc_decoder *d) {
    AVFrame *f = d->frame;
    int frames = f->nb_samples;
    int channels = f->ch_layout.nb_channels;
    if (frames <= 0 || channels <= 0) return 0;
    if (channels > MAX_CHANNELS) channels = MAX_CHANNELS;

    /* Where this frame starts: its timestamp, else the running count (a frame without one). */
    int64_t start;
    int64_t ts = f->best_effort_timestamp;
    if (d->linear_seek) {
        /* Counted, never read off guessed timestamps, so never "landed late" either. */
        start = d->position;
    } else if (ts != AV_NOPTS_VALUE) {
        AVStream *st = d->fmt->streams[d->stream];
        AVRational tb = st->time_base;
        start = av_rescale_q(ts - d->start_pts, tb, (AVRational){1, d->rate});
        /* A container counting coarser than samples (Matroska/WebM: milliseconds) cannot say where
         * a frame starts to the sample. Frames of a fixed size start on a grid of that size, offset
         * by the encoder's padding: the nearest grid point within the timestamp's precision is it. */
        int64_t precision = av_rescale_q(1, tb, (AVRational){1, d->rate});
        if (d->position_known && precision > 1) {
            /* Once placed, the count of decoded samples is exact and the timestamps are not. */
            start = d->position;
        } else if (precision > 1 && start > 0 && !d->coarse_skipped) {
            /* The first frame after a seek may come trimmed (the decoder drops its start-of-stream
             * padding again after a flush), so its size is not the grid's: it is pre-roll, decoded
             * and dropped, and the next, whole frame places the stream. */
            d->coarse_skipped = 1;
            return 0;
        } else if (precision > 1) {
            int64_t pad = st->codecpar->initial_padding;
            int64_t q = start + pad + frames / 2;
            int64_t k = q >= 0 ? q / frames : -((-q + frames - 1) / frames);
            int64_t snapped = k * frames - pad;
            if (llabs(snapped - start) <= precision) start = snapped;
        }
        d->position_known = 1;
    } else {
        start = d->position;
    }
    d->position = start + frames;

    int skip = 0;
    if (d->seek_target >= 0) {
        if (!d->position_known) {
            /* No timestamp to place it by: taken as landing on the target, as close as can be known. */
            d->seek_target = -1;
        } else {
            int64_t ahead = d->seek_target - start;
            if (ahead < 0 && d->linear_seek && d->seek_retries < MAX_SEEK_RETRIES) {
                /* Counted past it (it cannot be by timestamps here): from the index again. */
                d->seek_retries++;
                if (linear_from_index(d, d->seek_target) == 0) return 0;
            }
            if (ahead < 0 && !d->linear_seek && d->seek_target > 0 && d->seek_retries < MAX_SEEK_RETRIES) {
                /* Landed after the target: go further back and decode forward to it. */
                d->seek_retries++;
                int64_t back = d->seek_target - d->preroll - (int64_t)d->seek_retries * d->rate;
                int64_t target = d->seek_target;
                if (seek_to(d, back) == 0) {
                    d->seek_target = target;
                    return 0;
                }
            }
            if (ahead >= frames) return 0;
            if (ahead > 0) skip = (int)ahead;
            d->seek_target = -1;
        }
    }

    if (av_channel_layout_compare(&d->matrix_layout, &f->ch_layout) != 0) build_matrix(d, &f->ch_layout);

    int out = frames - skip;
    int need = out * d->out_channels;
    if (need > d->pending_capacity) {
        float *grown = realloc(d->pending, sizeof(float) * (size_t)need);
        if (!grown) return AVERROR(ENOMEM);
        d->pending = grown;
        d->pending_capacity = need;
    }
    enum AVSampleFormat fmt = (enum AVSampleFormat)f->format;
    int planar = av_sample_fmt_is_planar(fmt);
    enum AVSampleFormat packed = av_get_packed_sample_fmt(fmt);
    int bytes = av_get_bytes_per_sample(fmt);
    float *dst = d->pending;
    for (int i = skip; i < frames; i++) {
        float l = 0, r = 0;
        for (int c = 0; c < channels; c++) {
            float s = sample_at(f, planar, bytes, packed, f->ch_layout.nb_channels, c, i);
            l += s * d->weights[0][c];
            if (d->out_channels == 2) r += s * d->weights[1][c];
        }
        *dst++ = l;
        if (d->out_channels == 2) *dst++ = r;
    }
    d->pending_frames = out;
    d->pending_at = 0;
    return 1;
}

/* The next decoded frame into [pending]: 1 on samples, 0 at the end, negative on failure. */
static int next_frame(rc_decoder *d) {
    for (;;) {
        int r = avcodec_receive_frame(d->dec, d->frame);
        if (r == 0) {
            d->decoded += d->frame->nb_samples;
            int took = take_frame(d);
            av_frame_unref(d->frame);
            if (took != 0) return took;
            if (d->seek_target >= 0 && --d->budget <= 0) return RC_PENDING;
            continue;
        }
        if (r == AVERROR_EOF) return 0;
        if (r != AVERROR(EAGAIN)) {
            if (++d->bad_packets > MAX_BAD_PACKETS) return r;
            continue;
        }
        if (d->flushed) return 0;
        r = av_read_frame(d->fmt, d->pkt);
        if (r < 0) {
            /* A damaged stretch mid-file (or a demuxer asking to be asked again) is read past, up to
             * a limit; only the end, or one error too many, ends it. */
            if (r != AVERROR_EOF && !avio_feof(d->fmt->pb) && ++d->read_errors <= MAX_READ_ERRORS) continue;
            /* Drain what the decoder holds. */
            avcodec_send_packet(d->dec, NULL);
            d->flushed = 1;
            continue;
        }
        d->read_errors = 0;
        d->packets++;
        if (d->pkt->stream_index != d->stream) {
            av_packet_unref(d->pkt);
            continue;
        }
        int64_t counted = 0;
        if (d->linear_seek) {
            AVRational tb = d->fmt->streams[d->stream]->time_base;
            int64_t start = d->packet_sample;
            int64_t duration = d->pkt->duration > 0 ? av_rescale_q(d->pkt->duration, tb, (AVRational){1, d->rate}) : 0;
            if (d->packet_counting) {
                if (duration > 0) d->packet_sample += counted = duration; else d->packet_counting = 0;
                if (d->pkt->pos >= 0 && start - d->last_indexed >= d->rate) add_index(d, d->pkt->pos, start);
            }
            if (d->seek_target >= 0 && d->packet_counting && duration > 0 &&
                start + duration <= d->seek_target - d->preroll) {
                /* Far from the target: counted past, not decoded. */
                av_packet_unref(d->pkt);
                d->skipping = 1;
                if (--d->budget <= 0) return RC_PENDING;
                continue;
            }
            if (d->skipping) {
                /* Close enough: decoding starts here, the decoder clean of what came before. */
                d->skipping = 0;
                avcodec_flush_buffers(d->dec);
                d->position = d->clean_from = start;
            }
        }
        r = avcodec_send_packet(d->dec, d->pkt);
        av_packet_unref(d->pkt);
        if (r < 0 && r != AVERROR(EAGAIN)) {
            /* A corrupt packet is skipped; a file of nothing else gives up. Counted positions
             * stay with what was decoded: the rejected packet's samples never came out.
             * Known limit: a damaged packet passed over by a skip (never decoded) is still
             * counted, so after one the count can run a frame ahead of a full decode. */
            d->packet_sample -= counted;
            if (++d->bad_packets > MAX_BAD_PACKETS) return r;
        } else {
            d->bad_packets = 0;
        }
    }
}

rc_decoder *rc_decoder_open(const char *path, int mono, char *error, int error_size) {
    static int quiet = 0;
    if (!quiet) {
        av_log_set_level(AV_LOG_QUIET);
        quiet = 1;
    }
    rc_decoder *d = calloc(1, sizeof *d);
    if (!d) return NULL;
    d->seek_target = -1;
    d->out_channels = mono ? 1 : 2;

    int r = avformat_open_input(&d->fmt, path, NULL, NULL);
    if (r < 0) { set_error(error, error_size, "cannot open", r); goto fail; }
    r = avformat_find_stream_info(d->fmt, NULL);
    if (r < 0) { set_error(error, error_size, "cannot read the stream", r); goto fail; }
    const AVCodec *codec = NULL;
    r = av_find_best_stream(d->fmt, AVMEDIA_TYPE_AUDIO, -1, -1, &codec, 0);
    if (r < 0 || !codec) { set_error(error, error_size, "no audio this build can decode", r == AVERROR_DECODER_NOT_FOUND ? 0 : r); goto fail; }
    d->stream = r;
    AVStream *st = d->fmt->streams[d->stream];
    d->dec = avcodec_alloc_context3(codec);
    if (!d->dec) goto fail;
    r = avcodec_parameters_to_context(d->dec, st->codecpar);
    if (r < 0) { set_error(error, error_size, "bad codec parameters", r); goto fail; }
    d->dec->pkt_timebase = st->time_base;
    r = avcodec_open2(d->dec, codec, NULL);
    if (r < 0) { set_error(error, error_size, "cannot start the decoder", r); goto fail; }
    d->rate = d->dec->sample_rate > 0 ? d->dec->sample_rate : st->codecpar->sample_rate;
    if (d->rate <= 0) { set_error(error, error_size, "no sample rate", 0); goto fail; }
    d->start_pts = st->start_time != AV_NOPTS_VALUE ? st->start_time : 0;
    d->position_known = 1;
    d->last_indexed = INT64_MIN / 2;
    d->packet_counting = 1;
    if (d->fmt->duration_estimation_method == AVFMT_DURATION_FROM_BITRATE &&
        st->codecpar->codec_id == AV_CODEC_ID_MP3 && strcmp(d->fmt->iformat->name, "mp3") == 0) {
        /* No index: a constant-bitrate file still seeks exactly by its timestamps (CBR arithmetic
         * plus the landing check); only a variable one needs counting. */
        d->linear_seek = mp3_varies(path);
    }
    {
        const AVCodecDescriptor *desc = avcodec_descriptor_get(st->codecpar->codec_id);
        int lossless = desc && (desc->props & AV_CODEC_PROP_LOSSLESS);
        int64_t own = st->codecpar->seek_preroll > 0
            ? av_rescale(st->codecpar->seek_preroll, d->rate, st->codecpar->sample_rate > 0 ? st->codecpar->sample_rate : d->rate)
            : 0;
        d->preroll = lossless ? own : FFMAX(own, LOSSY_PREROLL_FRAMES);
        if (st->codecpar->codec_id == AV_CODEC_ID_MP3) d->preroll = FFMAX(d->preroll, MP3_PREROLL_FRAMES);
    }
    d->pkt = av_packet_alloc();
    d->frame = av_frame_alloc();
    if (!d->pkt || !d->frame) goto fail;
    build_matrix(d, &d->dec->ch_layout);
    return d;
fail:
    rc_decoder_close(d);
    return NULL;
}

void rc_decoder_info(const rc_decoder *d, rc_info *info) {
    memset(info, 0, sizeof *info);
    const AVStream *st = d->fmt->streams[d->stream];
    const AVCodecParameters *par = st->codecpar;
    info->sample_rate = d->rate;
    info->channels = d->out_channels;
    info->source_channels = par->ch_layout.nb_channels;
    const AVCodecDescriptor *desc = avcodec_descriptor_get(par->codec_id);
    if (desc && (desc->props & AV_CODEC_PROP_LOSSLESS)) {
        info->bits = par->bits_per_raw_sample > 0 ? par->bits_per_raw_sample : par->bits_per_coded_sample;
    }
    if (st->duration != AV_NOPTS_VALUE && st->duration > 0) {
        info->frames = av_rescale_q(st->duration, st->time_base, (AVRational){1, d->rate});
    } else if (d->fmt->duration != AV_NOPTS_VALUE && d->fmt->duration > 0) {
        info->frames = av_rescale(d->fmt->duration, d->rate, AV_TIME_BASE);
    }
    info->bit_rate = par->bit_rate > 0 ? par->bit_rate : d->fmt->bit_rate;
    snprintf(info->codec, sizeof info->codec, "%s", avcodec_get_name(par->codec_id));
}

int rc_decoder_read(rc_decoder *d, float *out, int max_frames) {
    int written = 0;
    d->budget = READ_BUDGET;
    while (written < max_frames) {
        if (d->pending_at < d->pending_frames) {
            int n = d->pending_frames - d->pending_at;
            if (n > max_frames - written) n = max_frames - written;
            memcpy(out + (size_t)written * d->out_channels,
                   d->pending + (size_t)d->pending_at * d->out_channels,
                   sizeof(float) * (size_t)n * d->out_channels);
            d->pending_at += n;
            written += n;
            continue;
        }
        int r = next_frame(d);
        if (r == 0) break;
        if (r == RC_PENDING) return written > 0 ? written : RC_PENDING;
        if (r < 0) return written > 0 ? written : r;
    }
    return written;
}

int rc_decoder_prepare(rc_decoder *d) {
    d->budget = READ_BUDGET;
    while (d->pending_at >= d->pending_frames) {
        int r = next_frame(d);
        if (r == 0) return 0;
        if (r == RC_PENDING) return RC_PENDING;
        if (r < 0) return r;
    }
    return 0;
}

int rc_decoder_seek(rc_decoder *d, int64_t frame) {
    if (frame < 0) frame = 0;
    d->seek_retries = 0;
    if (d->linear_seek) {
        if (d->skipping) {
            /* Mid-skip only the packet count is current (nothing decoded since): ahead of where
             * the skip has got to, it carries on there; behind it, from the index. */
            if (frame - d->preroll >= d->packet_sample) {
                d->seek_target = frame;
                return 0;
            }
            return linear_from_index(d, frame);
        }
        int64_t next = d->position - (d->pending_frames - d->pending_at);
        /* Ahead, unless too close after a clean start for the decoder to have settled there:
         * then from the index, with its pre-roll. */
        int settled = d->clean_from <= 0 || frame - d->preroll >= d->clean_from;
        if (d->position_known && frame >= next && settled) {
            /* Ahead: within what is pending, or counted forward to. */
            if (frame < d->position) {
                d->pending_at += (int)(frame - next);
            } else {
                d->pending_frames = d->pending_at = 0;
                d->seek_target = frame;
            }
            return 0;
        }
        return linear_from_index(d, frame);
    }
#ifdef RECHORD_TESTS
    int r = d->land_late ? seek_to(d, frame + d->rate) : seek_to(d, frame - d->preroll);
#else
    int r = seek_to(d, frame - d->preroll);
#endif
    if (r < 0) return r;
    d->seek_target = frame;
    return 0;
}

int rc_decoder_linear(const rc_decoder *d) {
    return d ? d->linear_seek : 0;
}

const char *rc_decoder_tag(const rc_decoder *d, const char *key) {
    const AVDictionaryEntry *e = av_dict_get(d->fmt->metadata, key, NULL, 0);
    if (!e) e = av_dict_get(d->fmt->streams[d->stream]->metadata, key, NULL, 0);
    return e && e->value && *e->value ? e->value : NULL;
}

int rc_decoder_artwork(const rc_decoder *d, const uint8_t **data) {
    for (unsigned i = 0; i < d->fmt->nb_streams; i++) {
        const AVStream *st = d->fmt->streams[i];
        if ((st->disposition & AV_DISPOSITION_ATTACHED_PIC) && st->attached_pic.size > 0) {
            *data = st->attached_pic.data;
            return st->attached_pic.size;
        }
    }
    *data = NULL;
    return 0;
}

void rc_decoder_close(rc_decoder *d) {
    if (!d) return;
    av_packet_free(&d->pkt);
    av_frame_free(&d->frame);
    avcodec_free_context(&d->dec);
    avformat_close_input(&d->fmt);
    av_channel_layout_uninit(&d->matrix_layout);
    free(d->pending);
    free(d->index_pos);
    free(d->index_sample);
    free(d);
}
