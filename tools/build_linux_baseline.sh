#!/usr/bin/env bash
# Baseline: OpenBF2's own Linux x86-64 client, built in its own container (engine/tools/linux/Containerfile),
# so the engine, its dependencies and the player's game files can be checked on a PC before the Android build.
# Needs podman (or docker) and the pinned sources in deps/ (tools/fetch_deps.sh). Output: out/linux-client/bin_linux/.
set -euo pipefail
cd "$(dirname "$0")/.."
ENGINE="$(command -v podman || command -v docker)"
"$ENGINE" build -t openbf2-linux-build -f engine/tools/linux/Containerfile engine/tools/linux
# unpacked here: the image has no xz
mkdir -p out/deps
[ -d out/deps/dxvk ] || { mkdir -p out/deps/dxvk && tar -xzf deps/dxvk-native-3.1.1-steamrt-sniper.tar.gz -C out/deps/dxvk; }
[ -d out/deps/vkd3d-2.1 ] || tar -xJf deps/vkd3d-2.1.tar.xz -C out/deps
[ -d out/deps/mojoshader-ad5dff84830c2863c841f4b1f4e3df78c705b383 ] || tar -xzf deps/mojoshader-ad5dff8.tar.gz -C out/deps
"$ENGINE" run --rm -v "$PWD":/w:z -w /w openbf2-linux-build bash -c '
  set -e
  J=$(nproc)
  DXVK=$(dirname "$(find /w/out/deps/dxvk -type d -name dxvk -path "*include*" | head -1)")/..
  DXVK=$(cd "$DXVK" && pwd)
  echo "DXVK prefix: $DXVK"
  [ -d out/nativefx ] || python3 engine/tools/linux/build-nativefx.py \
      --vkd3d-source /w/out/deps/vkd3d-2.1 \
      --mojo-source /w/out/deps/mojoshader-ad5dff84830c2863c841f4b1f4e3df78c705b383 \
      --output /w/out/nativefx --jobs $J
  cmake -S engine --preset linux-client -B /w/out/linux-client \
      -DBF2_DXVK_ROOT="$DXVK" -DBF2_FX_NATIVE_DEPS=/w/out/nativefx
  cmake --build /w/out/linux-client --target bf2_client -j $J
  ls -la /w/out/linux-client/bin_linux'
