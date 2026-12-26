#!/usr/bin/env bash
# The PC (x86-64 Linux) client with the OpenGL ES renderer (docs/gles-backend.md), built in OpenBF2's
# own container like tools/build_linux_baseline.sh (run that once first: it builds the shader-compiler
# dependencies in out/nativefx). Output: out/linux-gles/bin_linux/bf2_client.
set -euo pipefail
cd "$(dirname "$0")/.."
ENGINE="$(command -v podman || command -v docker)"
"$ENGINE" run --rm -v "$PWD":/w:z -w /w openbf2-linux-build bash -c '
  set -e
  DXVK=$(cd "$(dirname "$(find /w/out/deps/dxvk -type d -name dxvk -path "*include*" | head -1)")/.." && pwd)
  # MojoShader with its GLSL ES 3 profile (engine/tools/linux/build-nativefx.py, patched)
  [ -d out/nativefx-gles ] || python3 engine/tools/linux/build-nativefx.py \
      --vkd3d-source /w/out/deps/vkd3d-2.1 \
      --mojo-source /w/out/deps/mojoshader-ad5dff84830c2863c841f4b1f4e3df78c705b383 \
      --mojo-patch /w/patches/mojoshader-glsl-sm14.patch \
      --mojo-patch /w/patches/mojoshader-texld-modifiers.patch \
      --output /w/out/nativefx-gles --jobs "$(nproc)" > /w/out/nativefx-gles.log 2>&1
  cmake -S engine --preset linux-client -B /w/out/linux-gles \
      -DBF2_DXVK_ROOT="$DXVK" -DBF2_FX_NATIVE_DEPS=/w/out/nativefx-gles \
      -DBF2_LINUX_GLES=ON -DBF2_GLES_DIR=/w/gles > /w/out/linux-gles-configure.log
  cmake --build /w/out/linux-gles --target bf2_client -j "$(nproc)" > /w/out/linux-gles-build.log 2>&1 || { grep -nE "FAILED|error:|undefined reference|multiple definition" /w/out/linux-gles-build.log | head -40; exit 1; }
  ls -la /w/out/linux-gles/bin_linux/bf2_client'
