#!/usr/bin/env bash
# Plays the PC build of the port (Linux, OpenGL ES) in a window, with the PC copy of the game files
# (out/content) and its own profiles (out/state). Build it first with tools/build_linux_gles.sh.
#   tools/play_pc.sh              the main menu: Multiplayer > Join Local finds games hosted by phones
#   tools/play_pc.sh host [Map]   hosts Map (default Gulf_of_Oman), singleplayer 16 with bots, for phones to
#                                 join on this PC's address, port 16697 (it also shows in their LAN list)
# Each run's log is in out/runs-gles/<run>/client.log.
set -euo pipefail
cd "$(dirname "$0")/.."
BIN=out/linux-gles/bin_linux/bf2_client
[ -x "$BIN" ] || { echo "No PC build yet: run tools/build_linux_gles.sh first" >&2; exit 1; }
[ -f out/content/.openbf2-linux-test-content.json ] || { echo "No PC copy of the game files in out/content" >&2; exit 1; }
args=(--content out/content --state out/state --output-root out/runs-gles --skip-intros)
if [ "${1:-}" = host ]; then
    map="${2:-Gulf_of_Oman}"
    port=$(python3 -c 'import json; print(json.load(open("out/content/.openbf2-linux-test-content.json"))["server_port"])')
    address=$(ip -4 route get 1.1.1.1 2>/dev/null | sed -n 's/.* src \([0-9.]*\).*/\1/p')
    echo "Hosting $map: phones join $address, port $port (or find it in Multiplayer > Join Local)"
    args+=(--purpose "host $map for phones" --singleplayer-map "$map")
else
    args+=(--purpose "play from the main menu")
fi
exec python3 engine/tools/linux/client.py "$BIN" "${args[@]}"
