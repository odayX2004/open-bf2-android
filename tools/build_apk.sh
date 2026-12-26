#!/usr/bin/env bash
# The Android APK: OpenBF2 cross-compiled for arm64 (OpenGL ES 3 renderer) plus the Java app (SDL3
# activity, game-data import, bot settings, touch controls). Needs podman (or docker) and the pinned
# sources (tools/fetch_deps.sh). The APK contains no game data: the player imports their own BF2.
#   tools/build_apk.sh            -> out/android/OpenBF2.apk (unstripped libraries: out/android/symbols)
#   tools/build_apk.sh native     -> only the native libraries (out/android/engine, out/android/engine-pr)
# The engine is built twice: libbf2_client.so (Battlefield 2 and its mods, Python 2.3) and libbf2_client_pr.so
# (Project Reality, Python 2.7; docs/project-reality.md). The app loads one of them.
set -euo pipefail
cd "$(dirname "$0")/.."
ENGINE="$(command -v podman || command -v docker)"
BF2_ARMV82="${BF2_ARMV82:-1}"
tools/build_android_deps.sh
[ -d out/deps/dxvk ] || { mkdir -p out/deps/dxvk && tar -xzf deps/dxvk-native-3.1.1-steamrt-sniper.tar.gz -C out/deps/dxvk; }
# the signing key and Gradle's downloads persist between builds (out/ is not committed)
mkdir -p out/android/dotandroid out/android/gradle-home
# the build's name in the launcher and the log: UTC date and commit (+ when the tree has changes)
BUILD_NAME="$(date -u +%Y%m%d-%H%M) $(git rev-parse --short HEAD)$(git diff --quiet HEAD -- . ':!OpenBF2.apk' || echo +)"
BUILD_CODE=$(( ($(date -u +%s) - $(date -u -d 2026-01-01 +%s)) / 60 ))
"$ENGINE" run --rm -v "$PWD":/w:z -v "$PWD/out/android/dotandroid":/root/.android:z \
    -v "$PWD/out/android/gradle-home":/root/.gradle:z -w /w -e STAGE="${1:-apk}" -e BUILD_NAME="$BUILD_NAME" -e BUILD_CODE="$BUILD_CODE" \
    -e BF2_ARMV82="$BF2_ARMV82" bf2-android-build bash -c '
  set -e
  J=$(nproc); API=28
  TC=$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake
  P=/w/out/android/prefix
  DXVK=$(cd "$(dirname "$(find /w/out/deps/dxvk -type d -name dxvk -path "*include*" | head -1)")/.." && pwd)
  # build <directory> <targets> [more options]
  build() {
    local dir=$1 targets=$2; shift 2
    local cache=$dir/CMakeCache.txt
    cmake -S engine -B $dir -G Ninja \
        -DCMAKE_TOOLCHAIN_FILE=$TC -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-$API \
        -DANDROID_STL=c++_shared -DANDROID_DISABLE_FORMAT_STRING_CHECKS=ON \
        -DBF2_FRONTIER_DEFAULT_CONTINUE=ON \
        -DCMAKE_BUILD_TYPE=RelWithDebInfo -DBUILD_TESTING=OFF -DCMAKE_FIND_ROOT_PATH=$P \
        -DBF2_LINUX_CLIENT=ON -DBF2_LINUX_GLES=ON -DBF2_GLES_DIR=/w/gles -DBF2_ANDROID_COMPAT_DIR=/w/android/compat \
        -DBF2_ANDROID_SOURCES=/w/android/jni/AndroidJni.cpp \
        -DBF2_DXVK_ROOT="$DXVK" -DBF2_FX_NATIVE_DEPS=/w/out/android/nativefx \
        -DSDL3_DIR=$P/lib/cmake/SDL3 -DJPEG_INCLUDE_DIR=$P/include -DJPEG_LIBRARY=$P/lib/libjpeg.a \
        -DPNG_PNG_INCLUDE_DIR=$P/include -DPNG_LIBRARY=$P/lib/libpng.a \
        -DOPENSSL_ROOT_DIR=$P -DOPENSSL_USE_STATIC_LIBS=TRUE "$@" \
        > $dir-configure.log 2>&1 || { tail -30 $dir-configure.log; exit 1; }
    CFLAGS=$(sed -n "s/^CMAKE_C_FLAGS:STRING=//p" "$cache" | tail -1)
    CXXFLAGS=$(sed -n "s/^CMAKE_CXX_FLAGS:STRING=//p" "$cache" | tail -1)
    CFLAGS="${CFLAGS//-march=armv8.2-a+fp16+dotprod/}"
    CFLAGS="${CFLAGS//-march=armv8.2-a+fp16/}"
    CFLAGS="${CFLAGS//-mtune=cortex-a75/}"
    CXXFLAGS="${CXXFLAGS//-march=armv8.2-a+fp16+dotprod/}"
    CXXFLAGS="${CXXFLAGS//-march=armv8.2-a+fp16/}"
    CXXFLAGS="${CXXFLAGS//-mtune=cortex-a75/}"
    if [ "$BF2_ARMV82" = 1 ]; then
      CFLAGS="$CFLAGS -march=armv8.2-a+fp16 -mtune=cortex-a75"
      CXXFLAGS="$CXXFLAGS -march=armv8.2-a+fp16 -mtune=cortex-a75"
    fi
    cmake -S engine -B $dir -G Ninja \
        -DCMAKE_TOOLCHAIN_FILE=$TC -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-$API \
        -DANDROID_STL=c++_shared -DANDROID_DISABLE_FORMAT_STRING_CHECKS=ON \
        -DBF2_FRONTIER_DEFAULT_CONTINUE=ON \
        -DCMAKE_BUILD_TYPE=RelWithDebInfo -DBUILD_TESTING=OFF -DCMAKE_FIND_ROOT_PATH=$P \
        -DBF2_LINUX_CLIENT=ON -DBF2_LINUX_GLES=ON -DBF2_GLES_DIR=/w/gles -DBF2_ANDROID_COMPAT_DIR=/w/android/compat \
        -DBF2_ANDROID_SOURCES=/w/android/jni/AndroidJni.cpp \
        -DBF2_DXVK_ROOT="$DXVK" -DBF2_FX_NATIVE_DEPS=/w/out/android/nativefx \
        -DSDL3_DIR=$P/lib/cmake/SDL3 -DJPEG_INCLUDE_DIR=$P/include -DJPEG_LIBRARY=$P/lib/libjpeg.a \
        -DPNG_PNG_INCLUDE_DIR=$P/include -DPNG_LIBRARY=$P/lib/libpng.a \
        -DOPENSSL_ROOT_DIR=$P -DOPENSSL_USE_STATIC_LIBS=TRUE \
        -DCMAKE_C_FLAGS:STRING="$CFLAGS" -DCMAKE_CXX_FLAGS:STRING="$CXXFLAGS" "$@" \
        >> $dir-configure.log 2>&1 || { tail -30 $dir-configure.log; exit 1; }
    cmake --build $dir --target $targets -j $J -- -k 0 > $dir-build.log 2>&1 \
        || { grep -nE "FAILED|error:|undefined (symbol|reference)" $dir-build.log | head -60; exit 1; }
  }
  build /w/out/android/engine "bf2_client bf2_aidll"
  build /w/out/android/engine-pr bf2_client -DBF2_PROJECT_REALITY_DIR=/w/project-reality
  [ "$STAGE" = native ] && exit 0
  # jniLibs: stripped copies; the unstripped ones are kept for crash symbols
  BIN=/w/out/android/engine/bin_linux PR=/w/out/android/engine-pr
  L=/w/out/android/jniLibs/arm64-v8a; S=/w/out/android/symbols; rm -rf $L; mkdir -p $L $S
  STRIP=$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip
  for lib in $P/lib/libSDL3.so $P/lib/libopenal.so $BIN/libdice_py.so $BIN/libaidll.so /w/out/android/engine/libbf2_client.so \
             $PR/bin_linux/libdice_py27.so $PR/libbf2_client_pr.so \
             $ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so; do
    cp "$lib" $S/; $STRIP --strip-unneeded -o $L/$(basename "$lib") "$lib"
  done
  ls -la $L
  gradle -p /w/android assembleRelease --no-daemon -q -PbuildName="$BUILD_NAME" -PbuildCode="$BUILD_CODE" \
      -Pbf2Armv82="$BF2_ARMV82" 2>&1 | grep -v "^$" | tail -20
  cp /w/android/app/build/outputs/apk/release/app-release.apk /w/out/android/OpenBF2.apk'
[ "${1:-}" = native ] && exit 0
ls -la out/android/OpenBF2.apk
