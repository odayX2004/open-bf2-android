#!/usr/bin/env bash
# Android arm64 builds of the engine's third-party libraries, in the tools/android/Containerfile image:
# SDL3 (shared, with its Java glue), libjpeg-turbo (static), OpenAL Soft (shared, OpenSL ES/AAudio
# output) and the native effect compiler (vkd3d-shader + MojoShader glsles3, static).
# Output: out/android/prefix (headers, libraries, CMake packages) and out/android/nativefx.
set -euo pipefail
cd "$(dirname "$0")/.."
ENGINE="$(command -v podman || command -v docker)"
tools/fetch_deps.sh
"$ENGINE" build -q -t bf2-android-build -f tools/android/Containerfile tools/android > /dev/null
mkdir -p out/android/src
for a in SDL3-3.4.20.tar.gz libjpeg-turbo-3.1.0.tar.gz openal-soft-1.24.3.tar.gz libpng-1.6.47.tar.gz openssl-3.5.4.tar.gz; do
    d=out/android/src/${a%.tar.gz}
    [ -d "$d" ] || tar -xzf "deps/$a" -C out/android/src
done
[ -d out/deps/vkd3d-2.1 ] || { mkdir -p out/deps && tar -xJf deps/vkd3d-2.1.tar.xz -C out/deps; }
[ -d out/deps/mojoshader-ad5dff84830c2863c841f4b1f4e3df78c705b383 ] || tar -xzf deps/mojoshader-ad5dff8.tar.gz -C out/deps
"$ENGINE" run --rm -v "$PWD":/w:z -w /w bf2-android-build bash -c '
  set -e
  J=$(nproc); API=28
  TC=$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake
  A="-G Ninja -DCMAKE_TOOLCHAIN_FILE=$TC -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-$API -DCMAKE_BUILD_TYPE=Release"
  P=/w/out/android/prefix; B=/w/out/android/build; mkdir -p $P $B
  step() { echo "== $1"; }
  if [ ! -f $P/lib/libSDL3.so ]; then step SDL3
    cmake -S out/android/src/SDL3-3.4.20 -B $B/sdl3 $A -DCMAKE_INSTALL_PREFIX=$P \
      -DSDL_SHARED=ON -DSDL_STATIC=OFF -DSDL_TEST_LIBRARY=OFF -DSDL_EXAMPLES=OFF > $B/sdl3.log
    cmake --build $B/sdl3 --target install -j $J >> $B/sdl3.log
  fi
  if [ ! -f $P/lib/libjpeg.a ]; then step libjpeg-turbo
    cmake -S out/android/src/libjpeg-turbo-3.1.0 -B $B/jpeg $A -DCMAKE_INSTALL_PREFIX=$P \
      -DENABLE_SHARED=OFF -DENABLE_STATIC=ON -DWITH_TURBOJPEG=OFF -DCMAKE_POSITION_INDEPENDENT_CODE=ON > $B/jpeg.log
    cmake --build $B/jpeg --target install -j $J >> $B/jpeg.log
  fi
  if [ ! -f $P/lib/libcrypto.a ]; then step "OpenSSL (libcrypto)"
    ( cd out/android/src/openssl-3.5.4 && export ANDROID_NDK_ROOT=$ANDROID_NDK_HOME \
        PATH=$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH \
      && ./Configure android-arm64 -D__ANDROID_API__=$API no-shared no-tests no-apps no-docs no-module \
           --prefix=$P --libdir=lib > $B/openssl.log 2>&1 \
      && make -j$J build_libs >> $B/openssl.log 2>&1 && make install_dev >> $B/openssl.log 2>&1 ) \
      || { tail -20 $B/openssl.log; exit 1; }
  fi
  if [ ! -f $P/lib/libpng.a ]; then step libpng
    cmake -S out/android/src/libpng-1.6.47 -B $B/png $A -DCMAKE_INSTALL_PREFIX=$P \
      -DPNG_SHARED=OFF -DPNG_STATIC=ON -DPNG_TESTS=OFF -DPNG_TOOLS=OFF -DCMAKE_POSITION_INDEPENDENT_CODE=ON > $B/png.log
    cmake --build $B/png --target install -j $J >> $B/png.log
  fi
  if [ ! -f $P/lib/libopenal.so ]; then step "OpenAL Soft"
    cmake -S out/android/src/openal-soft-1.24.3 -B $B/openal $A -DCMAKE_INSTALL_PREFIX=$P \
      -DALSOFT_UTILS=OFF -DALSOFT_EXAMPLES=OFF -DALSOFT_TESTS=OFF -DALSOFT_INSTALL_CONFIG=OFF \
      -DALSOFT_BACKEND_OPENSL=ON -DALSOFT_REQUIRE_OPENSL=ON > $B/openal.log
    cmake --build $B/openal --target install -j $J >> $B/openal.log
  fi
  if [ ! -d /w/out/android/nativefx/mojo ]; then step "vkd3d-shader + MojoShader"
    BIN=$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin
    # only the SPIR-V headers from the image, not its glibc headers
    mkdir -p /w/out/android/spirv-include && cp -r /usr/include/spirv /w/out/android/spirv-include/
    CPPFLAGS="-I/w/out/android/spirv-include" \
    CC=$BIN/aarch64-linux-android$API-clang CXX=$BIN/aarch64-linux-android$API-clang++ \
    AR=$BIN/llvm-ar RANLIB=$BIN/llvm-ranlib STRIP=$BIN/llvm-strip \
    python3 engine/tools/linux/build-nativefx.py --host aarch64-linux-android \
      --cmake-arg=-DCMAKE_TOOLCHAIN_FILE=$TC --cmake-arg=-DANDROID_ABI=arm64-v8a --cmake-arg=-DANDROID_PLATFORM=android-$API \
      --vkd3d-source /w/out/deps/vkd3d-2.1 \
      --mojo-source /w/out/deps/mojoshader-ad5dff84830c2863c841f4b1f4e3df78c705b383 \
      --mojo-patch /w/patches/mojoshader-glsl-sm14.patch \
      --mojo-patch /w/patches/mojoshader-texld-modifiers.patch \
      --output /w/out/android/nativefx --jobs $J
  fi
  # an output folder from before the newest MojoShader patch: patch and rebuild that library in place
  N=/w/out/android/nativefx
  if patch -p1 -d $N/mojo-src --forward --dry-run < patches/mojoshader-texld-modifiers.patch > /dev/null 2>&1; then
    patch -p1 -d $N/mojo-src --forward < patches/mojoshader-texld-modifiers.patch
  fi
  step MojoShader; cmake --build $N/mojo -j $J > $B/mojo.log || { tail -20 $B/mojo.log; exit 1; }
  ls $P/lib'
