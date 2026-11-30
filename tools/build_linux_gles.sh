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
  cmake -S engine --preset linux-client -B /w/out/linux-gles \
      -DBF2_DXVK_ROOT="$DXVK" -DBF2_FX_NATIVE_DEPS=/w/out/nativefx \
      -DBF2_LINUX_GLES=ON -DBF2_GLES_DIR=/w/gles > /w/out/linux-gles-configure.log
  cmake --build /w/out/linux-gles --target bf2_client -j "$(nproc)" 2>&1 | grep -E "error|Error|warning: |FAILED|undefined reference|Linking CXX executable" | head -80
  ls -la /w/out/linux-gles/bin_linux/bf2_client'
