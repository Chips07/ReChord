#!/usr/bin/env bash
# Builds build/ios-native/<sdk>/librechordnative.a for the iOS app: librempeg's
# libavformat + libavcodec (+ the libavfilter and libavutil they need) and the
# C wrapper in native/ios, merged into one static library per SDK
# (iphoneos = devices, iphonesimulator = Apple-silicon simulators).
#
# Same librempeg commit and licence terms as build.sh (GPLv3, no AGPL parts),
# with avformat on: the iOS player demuxes its files itself.
#
# Needs Xcode's command-line tools, git and make. Gradle runs this before the
# iOS cinterop (iosShared/build.gradle.kts); it only rebuilds what changed.
set -euo pipefail

LIBREMPEG_URL=https://github.com/librempeg/librempeg
LIBREMPEG_COMMIT=8e8b221e207f685119fcfe276ae28c94ff6f5aa0
IOS_MIN=17.2

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
WORK="${WORK:-$REPO/build/ffmpeg}"
OUT="${OUT:-$REPO/build/ios-native}"
JOBS="${JOBS:-$(sysctl -n hw.ncpu)}"

DECODERS=ac4,alac,ac3,eac3,truehd,mlp,dca,flac,mp3,mp3float,aac,aac_latm,vorbis,opus,ape,wavpack
DECODERS=$DECODERS,pcm_s16le,pcm_s16be,pcm_s24le,pcm_s24be,pcm_s32le,pcm_s32be,pcm_f32le,pcm_f32be,pcm_f64le,pcm_u8,pcm_alaw,pcm_mulaw
DEMUXERS=mov,matroska,ogg,flac,wav,w64,aiff,caf,mp3,aac,ape,wv,ac3,eac3,ac4,dts,truehd
PARSERS=aac,ac3,dca,flac,mlp,mpegaudio,opus,vorbis
# librempeg's Opus decoder resamples SILK frames through its own filter graph.
FILTERS=abuffer,abuffersink,ardftsrc

SRC="$WORK/librempeg"
if [ ! -d "$SRC/.git" ]; then
    mkdir -p "$SRC"
    git -C "$SRC" init -q
    git -C "$SRC" remote add origin "$LIBREMPEG_URL"
fi
if [ "$(git -C "$SRC" rev-parse -q --verify HEAD 2>/dev/null)" != "$LIBREMPEG_COMMIT" ]; then
    git -C "$SRC" -c core.autocrlf=false fetch -q --depth 1 origin "$LIBREMPEG_COMMIT"
    git -C "$SRC" -c advice.detachedHead=false checkout -q "$LIBREMPEG_COMMIT"
fi

# A stamp of everything that shapes the FFmpeg part, so a changed list rebuilds it.
STAMP="$LIBREMPEG_COMMIT $IOS_MIN $DECODERS $DEMUXERS $PARSERS $FILTERS"

build_sdk() {
    local sdk=$1 target=$2
    local build="$WORK/ios/$sdk" prefix="$WORK/ios/$sdk/prefix"
    local sysroot cc
    sysroot="$(xcrun --sdk "$sdk" --show-sdk-path)"
    cc="$(xcrun --sdk "$sdk" -f clang)"

    if [ "$(cat "$prefix/.stamp" 2>/dev/null)" != "$STAMP" ]; then
        echo "==> librempeg for $sdk"
        rm -rf "$build"
        mkdir -p "$build"
        # Out of tree: one source, two SDKs.
        (cd "$build" && "$SRC/configure" \
            --prefix="$prefix" \
            --enable-cross-compile --target-os=darwin --arch=aarch64 \
            --sysroot="$sysroot" --cc="$cc" \
            --extra-cflags="-target $target -O2" --extra-ldflags="-target $target" \
            --enable-gpl --enable-version3 \
            --enable-static --disable-shared --enable-pic \
            --disable-autodetect --disable-programs --disable-doc \
            --disable-avdevice --disable-swscale \
            --enable-avformat --enable-avfilter \
            --disable-network --disable-everything \
            --enable-protocol=file \
            --enable-decoder="$DECODERS" --enable-demuxer="$DEMUXERS" --enable-parser="$PARSERS" \
            --enable-filter="$FILTERS" \
            >/dev/null)
        make -C "$build" -j"$JOBS" >/dev/null
        make -C "$build" install >/dev/null
        echo "$STAMP" > "$prefix/.stamp"
    fi

    echo "==> wrapper for $sdk"
    local objs="$build/wrapper"
    rm -rf "$objs"
    mkdir -p "$objs" "$OUT/$sdk"
    for src in "$REPO"/native/ios/*.c; do
        "$cc" -target "$target" -isysroot "$sysroot" -O2 -fPIC -Wall \
            -I"$prefix/include" -I"$REPO/native/ios/include" \
            -c "$src" -o "$objs/$(basename "$src" .c).o"
    done
    # The Automix analyser, as the desktop's CMake builds it (no -ffast-math: its arithmetic is
    # tuned against exact IEEE behaviour).
    for src in "$REPO"/native/ios/*.cpp "$REPO"/native/analyzer/analysis_json.cpp \
        "$REPO"/native/analyzer/audio_analysis.cpp "$REPO"/native/analyzer/tempo_analysis.cpp \
        "$REPO"/native/analyzer/resampler.cpp; do
        "$cc"++ -target "$target" -isysroot "$sysroot" -std=c++17 -O3 -fPIC -Wall \
            -I"$REPO/native" -I"$REPO/native/ios/include" \
            -c "$src" -o "$objs/$(basename "$src" .cpp).o"
    done
    # avcodec and avfilter reference each other in librempeg; one archive settles it.
    xcrun libtool -static -no_warning_for_no_symbols -o "$OUT/$sdk/librechordnative.a" \
        "$objs"/*.o "$prefix/lib/libavformat.a" "$prefix/lib/libavcodec.a" \
        "$prefix/lib/libavfilter.a" "$prefix/lib/libavutil.a"
    echo "    $(wc -c < "$OUT/$sdk/librechordnative.a") bytes -> $OUT/$sdk/librechordnative.a"

    # The same, with the test-only entry points (RECHORD_TESTS), for the iOS test binaries alone.
    local tests="$build/wrapper-tests"
    rm -rf "$tests"
    mkdir -p "$tests"
    cp "$objs"/*.o "$tests"/
    for src in "$REPO"/native/ios/*.c; do
        "$cc" -target "$target" -isysroot "$sysroot" -O2 -fPIC -Wall -DRECHORD_TESTS \
            -I"$prefix/include" -I"$REPO/native/ios/include" \
            -c "$src" -o "$tests/$(basename "$src" .c).o"
    done
    xcrun libtool -static -no_warning_for_no_symbols -o "$OUT/$sdk/librechordnative-tests.a" \
        "$tests"/*.o "$prefix/lib/libavformat.a" "$prefix/lib/libavcodec.a" \
        "$prefix/lib/libavfilter.a" "$prefix/lib/libavutil.a"
}

SDKS="${SDKS:-iphoneos iphonesimulator}"
for sdk in $SDKS; do
    case $sdk in
        iphoneos) build_sdk iphoneos "arm64-apple-ios$IOS_MIN" ;;
        iphonesimulator) build_sdk iphonesimulator "arm64-apple-ios$IOS_MIN-simulator" ;;
        *) echo "unknown SDK $sdk" >&2; exit 1 ;;
    esac
done
