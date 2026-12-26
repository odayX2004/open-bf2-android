#!/usr/bin/env bash
# Downloads the pinned third-party sources into deps/ and checks their SHA-256. Nothing here is game data.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p deps/python27
fetch() { # file url sha256
    if [ ! -f "deps/$1" ]; then curl -sSLf -o "deps/$1.part" "$2" && mv "deps/$1.part" "deps/$1"; fi
    echo "$3  deps/$1" | sha256sum -c --quiet - || { echo "checksum mismatch: deps/$1" >&2; exit 1; }
}
fetch dxvk-native-3.1.1-steamrt-sniper.tar.gz \
    https://github.com/doitsujin/dxvk/releases/download/v3.1.1/dxvk-native-3.1.1-steamrt-sniper.tar.gz \
    506fa1ea5bb6ce9a89e11436f7ab5191bc0196e8a577e0cf0b16a45bbc9991b7
fetch vkd3d-2.1.tar.xz https://dl.winehq.org/vkd3d/source/vkd3d-2.1.tar.xz \
    7510146aff2adfb4ae07ab890701a607e5ff7c66e57100cfc9f630ec92eeda6a
fetch mojoshader-ad5dff8.tar.gz \
    https://github.com/icculus/mojoshader/archive/ad5dff84830c2863c841f4b1f4e3df78c705b383.tar.gz \
    728ff9098115059c4012895b7a85065688c857fdadf9fbc04484fec8c7be3081
fetch SDL3-3.4.20.tar.gz https://github.com/libsdl-org/SDL/releases/download/release-3.4.20/SDL3-3.4.20.tar.gz \
    f3bb06f55bed9557227a700af2ea62e49497ebdf58037732a731a5fb3ef8581f
fetch openal-soft-1.24.3.tar.gz https://github.com/kcat/openal-soft/archive/refs/tags/1.24.3.tar.gz \
    7e1fecdeb45e7f78722b776c5cf30bd33934b961d7fd2a11e0494e064cc631ce
fetch libjpeg-turbo-3.1.0.tar.gz \
    https://github.com/libjpeg-turbo/libjpeg-turbo/releases/download/3.1.0/libjpeg-turbo-3.1.0.tar.gz \
    9564c72b1dfd1d6fe6274c5f95a8d989b59854575d4bbee44ade7bc17aa9bc93
fetch libpng-1.6.47.tar.gz https://github.com/pnggroup/libpng/archive/refs/tags/v1.6.47.tar.gz \
    631a4c58ea6c10c81f160c4b21fa8495b715d251698ebc2552077e8450f30454
fetch openssl-3.5.4.tar.gz https://github.com/openssl/openssl/releases/download/openssl-3.5.4/openssl-3.5.4.tar.gz \
    967311f84955316969bdb1d8d4b983718ef42338639c621ec4c34fddef355e99
# Project Reality's scripts are compiled for Python 2.7 (project-reality/python27)
fetch python27/Python-2.7.18.tar.xz https://www.python.org/ftp/python/2.7.18/Python-2.7.18.tar.xz \
    b62c0e7937551d0cc02b8fd5cb0f544f9405bafc9a54d3808ed4594812edef43
[ -d deps/python27/Python-2.7.18 ] || tar -xJf deps/python27/Python-2.7.18.tar.xz -C deps/python27
echo "deps/ verified"
