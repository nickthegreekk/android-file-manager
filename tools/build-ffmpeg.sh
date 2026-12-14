#!/bin/bash
# Builds FFmpeg 6.0 statically for arm64-v8a into app/src/main/jni/ffmpeg/android-libs,
# which the CMake build (app/src/main/jni/CMakeLists.txt) links into libffmpegJNI.so.
# Decoders: the ones Android/LineageOS lacks (E-AC3/AC-3, DTS, TrueHD/MLP) plus a few pure-FFmpeg ones.
# FFmpeg is LGPL-2.1+ built without --enable-gpl; see docs/PROVENANCE.md.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
FF="$ROOT/app/src/main/jni/ffmpeg"
SDK="${ANDROID_SDK:-/mnt/SSD1TB/android-sdk}"
NDK="${ANDROID_NDK:-$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -1)}"
TC="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
API="${API:-30}"
mkdir -p "$FF" && cd "$FF"
[ -f configure ] || curl -sL https://ffmpeg.org/releases/ffmpeg-6.0.tar.xz | tar xJ --strip-components=1
./configure --libdir=android-libs/arm64-v8a --arch=aarch64 --cpu=armv8-a \
  --cross-prefix="$TC/aarch64-linux-android$API-" --nm="$TC/llvm-nm" --ar="$TC/llvm-ar" \
  --ranlib="$TC/llvm-ranlib" --strip="$TC/llvm-strip" \
  --target-os=android --enable-static --disable-shared --disable-doc --disable-programs --disable-everything \
  --disable-avdevice --disable-avformat --disable-swscale --disable-postproc --disable-avfilter --disable-symver \
  --enable-swresample --extra-ldexeflags=-pie --disable-v4l2-m2m --disable-vulkan \
  --enable-decoder=ac3 --enable-decoder=eac3 --enable-decoder=dca --enable-decoder=truehd --enable-decoder=mlp \
  --enable-decoder=alac --enable-decoder=flac --enable-decoder=opus --enable-decoder=vorbis
make -j"$(nproc)"
make install-libs
echo "Built: $(ls -la android-libs/arm64-v8a/*.a)"
