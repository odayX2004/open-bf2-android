#!/usr/bin/env bash
# The PC client for the Project Reality mod (docs/project-reality.md): tools/build_linux_gles.sh with Python 2.7
# and project-reality/. Output: out/linux-gles-pr/bin_linux/bf2_client.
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
  cmake -S engine --preset linux-client -B /w/out/linux-gles-pr \
      -DBF2_DXVK_ROOT="$DXVK" -DBF2_FX_NATIVE_DEPS=/w/out/nativefx-gles \
      -DBF2_LINUX_GLES=ON -DBF2_GLES_DIR=/w/gles -DBF2_PROJECT_REALITY_DIR=/w/project-reality > /w/out/linux-gles-pr-configure.log
  cmake --build /w/out/linux-gles-pr --target bf2_client -j "$(nproc)" -- -k 0 > /w/out/linux-gles-pr-build.log 2>&1 || { grep -nE "FAILED|error:|undefined reference|multiple definition" /w/out/linux-gles-pr-build.log | head -40; exit 1; }
  ls -la /w/out/linux-gles-pr/bin_linux/bf2_client'
