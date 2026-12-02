# OpenBF2 for Android

An Android port of [OpenBF2](https://github.com/kr4uzi/OpenBF2) (the open-source Battlefield 2 engine),
aimed at phones whose GPUs have only Vulkan 1.1 and no BC texture compression, such as the Galaxy A25
(Mali-G68). The port renders through OpenGL ES 3.

## Status

The APK builds with `tools/build_apk.sh` and runs on a Galaxy A25 (Android 16, Mali-G68): menus,
singleplayer and co-op with bots at 16, 32 and 64 players on the Battlefield 2 and Special Forces maps,
and touch controls. Big maps play without crashing, including the whole-map 64-player layers of
community packs. Progress and the reasons behind each fix are in [docs/gles-backend.md](docs/gles-backend.md).

Known problems:

- LAN: a game hosted on the phone (singleplayer and co-op included) shows in the LAN list, and OpenBF2's
  PC client, which runs the phone's join code, joined one and loaded the map. The phone joining another
  game is not tested on a phone yet. Joining needs a CD key: BF2 answers the server's challenge with it,
  and without one the client left every server right after connecting. The app makes a random key for
  each install (LAN servers accept any key); servers that check keys need your own, which you can enter in
A game the phone hosts checks the joining player's files ("modified content") against its own as
  well as DICE's fingerprints: the app adds bot layers to every map, so they never match DICE's, but
  another phone with the same game files and app version does. Different files are turned away (the
  host's log says which part, [content]); a phone that went through older app versions can differ from a
  fresh install in its map archives. Joining a PC server that checks content still fails.
- Bots in boats, on maps whose navigation data has no boat route type (Gulf of Oman, Sharqi Peninsula,
  Zatar Wetlands, and Devils Perch, Ghost Town and Mass Destruction in Special Forces), plan with the
  tank routes, so they may not find a way across water.
- Voice chat plays other players but does not record: the app has no microphone permission.

## What is here

- `engine/`: OpenBF2 as a git submodule, kept unmodified. The port's engine changes are a patch.
- `patches/0001-gles-native-device.patch`: the engine changes. They build OpenBF2's native Direct3D 9
  device (from the macOS client) on Linux and Android with an OpenGL ES 3 backend, and add the port's
  fixes (bots that move and do not crash on 32/64-player maps, all weapons unlocked) and its log lines.
- `gles/`: the OpenGL ES 3 bridge (`GlesBridge.cpp`) and the GLSL shader fix-ups (`GlslPatch.inc`).
- `android/`: the app. The launcher (`SetupActivity.java`) imports the game data and adds maps, and
  holds the bot, graphics and touch settings. `MapSizes.java` makes the bot layers for every map size,
  and `FpsPad.java` is the touch controls. `jni/` holds the native glue and `compat/` small build shims.
- `tools/`:
  - `build_apk.sh`: the APK.
  - `build_android_deps.sh`: the third-party libraries for Android.
  - `android/Containerfile`: the build image (Android SDK and NDK r27).
  - `fetch_deps.sh`: downloads the pinned third-party sources and checks their SHA-256.
  - `build_linux_gles.sh` and `build_linux_baseline.sh`: PC builds for testing (OpenGL ES, and the
    DXVK reference).
  - `map_sizes.py` and `bot_settings.py`: the app's bot layers and bot settings for a PC copy of the
    game.
- `docs/gles-backend.md`: design, status, and the reasons behind each fix.

The iPhone port of the same engine and app is a separate repository:
[open-bf2-ios](https://github.com/sami16kazah/open-bf2-ios).

## Installing

1. Build the APK (see [Building the APK](#building-the-apk)) and install `out/android/OpenBF2.apk` on
   the phone. Either open the file on the phone and allow installing from that source, or run
   `adb install -r out/android/OpenBF2.apk`. The phone needs Android 9 or newer and a 64-bit (arm64)
   processor.
2. Start OpenBF2. The launcher asks for your own Battlefield 2 1.50 installation:
   - copy its folder (the one holding `mods` and `python`) to the phone and choose it; about 4 GB are
     copied into the app, and the Windows `.exe`/`.dll` files are skipped;
   - or, from a PC over USB, copy `mods`, `python`, `Settings` and `pylib-2.3.4.zip` to
     `Android/data/io.github.sami16kazah.openbf2/files/game`.
3. After the import the launcher makes the bot layers for every map and shows its progress.

A newer APK installs over the older one when it is signed with the same key. The build keeps its key
in `out/android/dotandroid`.

## In the app

- Bots in singleplayer and in co-op games you host (LAN or internet), on every map at 16, 32 and 64
  players. BF2's own navigation data for bots covers only each map's 16-player area, so on the original
  maps 32/64-player bot games play the 16-player area (its border included) with more bots; bots cannot
  move on the big conquest layouts. Community map packs that bring navigation data for the whole map
  (16/32/64-player singleplayer packs, 64-player co-op layers) give 32/64 the full map, and their own
  32/64 layers are kept: add them with Add maps. The layers are made on your own copy at import, and an
  older import is repaired at the next launcher start.
- Add maps (launcher): pick a folder on the phone that holds maps (folders with a server.zip, such as a
  pack's Levels folder). Each map replaces the one of the same name once its copy is complete, and then
  gets its bot layers. Maps can also be copied from a PC over USB straight into
  Android/data/io.github.sami16kazah.openbf2/files/game/mods/bf2/Levels (Android keeps the phone's own
  file apps out of Android/data): the launcher sets up the new or replaced ones at its next start.
- Launcher options: Battlefield 2 or Special Forces, number of bots, bot skill, all weapons unlocked,
  intro videos (off by default; the ESC button skips videos and closes menus), graphics Low / Medium /
  High. The phone's GPU has no DXT (S3TC) support, so textures are unpacked when loaded: Medium (the
  default) loads them at half size, a quarter of the memory, which big maps need on a phone.
- Singleplayer lists each map at 16/32/64 when the map has bot navigation data. The original Kubra Dam,
  Wake Island 2007, Operation Blue Pearl, Iron Gator and Leviathan shipped without it; some community
  versions add it.
- Touch controls that follow what you are doing (only what works right now is shown; MORE holds every
  other key):
  - on foot: a floating move stick (push it all the way for sprint), drag the right side to look, FIRE
    (slide it to aim while firing), AIM, JUMP, CROUCH (hold or swipe down for prone), and WPN for the left
    thumb (tap = previous weapon, hold = a fan of your weapon slots); RELOAD, ENTER and PICKUP appear
    only when they would do something; SPOT beside the minimap (tap to spot; hold, slide to a radio
    message and lift to send it); tap the minimap for the big map;
  - skydiving shows only CHUTE (on both sides; a tap opens the parachute as soon as the game allows it);
    under the canopy the stick glides; on ladders and ziplines it climbs and LET GO lets go;
  - land vehicles and boats: a drive stick; the right side is an aim stick that keeps the turret turning
    while held; FIRE, MG/TOW/ALT, SMOKE, WPN, CAM, SEAT (tap = next free seat, hold = pick one) and EXIT
    (hold to confirm); gunner and passenger seats get a left FIRE;
  - jets and helicopters: the stick is throttle (push all the way for afterburner) or collective, and
    rudder/yaw sideways; the right side is a flight stick; FIRE, missiles/bombs, FLARES, LOOK (hold and
    slide), EJECT (hold). In a helicopter, tilt mode (on by default): the right stick sets how far
    it leans (push up to fly forward) and a released stick levels it; the left stick's up/down sets the
    climb rate and centred holds the height; sideways turns it, harder the further you push;
  - locks: lift the left thumb in the ring above the stick to keep running (RUN), driving (CRUISE) or
    full throttle (THR); tap the tag to unlock;
  - AIM and RELOAD check the weapon's answer and press again when a press was lost; an empty magazine
    reloads by itself; a bolt-action rifle zooms back in after its shot;
  - leaders get ORDERS (squad rose) and CMDR; questions (squad invites, commander requests) show YES/NO;
  - MORE: menu, map, score, chat, keyboard, squads, weapon slots or seats, horn, drop kit, console;
  - the spawn screen, the commander screen and the other in-game screens: tap where you want to click;
    R-CLICK makes the next tap a right click (commander orders), ZOOM +/- zoom the map;
  - menus: touch is the mouse; KEYS opens the keyboard.
  The launcher sets look speed (and while zoomed), the AIM button (toggle, hold, toggle + peek), turret
  and flight stick speed, vehicle aiming (stick or drag), the WPN tap, the exit hold, the shortest key
  press, button size and visibility, the crouch toggle, re-zoom, auto-reload, the forward lock, the left
  FIRE, hints, the flight stick direction and vibration, helicopter tilt mode and its lean at full stick, and the
  spread of your own weapons (25-100 % of the
  game's, in games the phone hosts; bots keep theirs).
- Log for bug reports: Android/data/io.github.sami16kazah.openbf2/files/openbf2.log (the run before it
  is openbf2.prev.log, which is the one to send after a crash). The launcher shows the build's date and
  commit. Besides the engine's own lines the log has:
  - `[level]`: the layer each level plays;
  - `[AI]`: the bots' strategic areas, and the route types a map lacks;
  - `[bots]`: spawns, refused spawns with the reason, deaths with who hit them and with what, revives,
    and every 20 s a summary per team (bots up, down and dead, moving or not, tickets, spawn groups
    open to bots);
  - `[lan]` and `[join]`: the LAN search (who answered, what was listed) and each step of a join, with
    the server's refusal code when it ends;
  - `[crash]`: the signal and the backtrace of a crash.

## Game data

This repository contains no game files. You need your own Battlefield 2 installation (version 1.50).
The port reads the game data from your device.

## Building the APK

```bash
git submodule update --init
git -C engine apply ../patches/0001-gles-native-device.patch
tools/build_apk.sh            # out/android/OpenBF2.apk
```

The build runs in podman (or docker). The first run builds the `bf2-android-build` image, which
downloads the Android SDK and NDK and accepts the Android SDK license, and then the third-party
libraries. `tools/build_apk.sh native` builds only the native libraries. The unstripped libraries in
`out/android/symbols` turn a `[crash]` backtrace from the log into source lines (`llvm-symbolizer` from
the NDK).

The engine submodule stays at upstream's commit. After changing engine code, save the change with
`git -C engine diff > patches/0001-gles-native-device.patch`.

## Build on a Linux PC (for testing)

```bash
git submodule update --init
git -C engine apply ../patches/0001-gles-native-device.patch
tools/build_linux_gles.sh
```

Both PC build scripts use podman and the engine's own `tools/linux/Containerfile`.
