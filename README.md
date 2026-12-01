# OpenBF2 for Android

An Android port of [OpenBF2](https://github.com/kr4uzi/OpenBF2) (the open-source Battlefield 2 engine),
aimed at phones whose GPUs have only Vulkan 1.1 and no BC texture compression, such as the Galaxy A25
(Mali-G68).

Status: work in progress. No APK yet. Progress is tracked in [docs/gles-backend.md](docs/gles-backend.md).

## What is here

- `engine/`: OpenBF2 as a git submodule, kept unmodified.
- `patches/0001-gles-native-device.patch`: engine changes that build OpenBF2's native Direct3D 9 device
  (from the macOS client) on Linux and Android, with an OpenGL ES 3 backend.
- `gles/`: the OpenGL ES 3 bridge (`GlesBridge.cpp`) and the GLSL shader fix-ups (`GlslPatch.inc`).
- `tools/`: container builds of the DXVK reference client and the OpenGL ES client on Linux.

## In the app

- Bots in singleplayer and in co-op games you host (LAN or internet), on every map at 16, 32 and 64
  players. The bot layers for 32/64 are made from the conquest layouts on your own copy at import.
- Launcher options: Battlefield 2 or Special Forces, number of bots, bot skill, all weapons unlocked,
  intro videos (off by default; the ESC button skips videos and closes menus), graphics Low / Medium /
  High. The phone's GPU has no DXT (S3TC) support, so textures are unpacked when loaded: Medium (the
  default) loads them at half size, a quarter of the memory, which big maps need on a phone.
- Singleplayer lists every map at 16/32/64 where the map has bot navigation data (all but Kubra Dam,
  Wake Island 2007, Operation Blue Pearl, Iron Gator and Leviathan, which shipped without it).
- Touch controls that follow what you are doing:
  - on foot: move stick (sprint when pushed all the way), drag to look, FIRE (drag it to aim while
    firing), AIM, JUMP, CROUCH (stays down until pressed again), PRONE, RELOAD, USE, NEXT weapon, CHUTE;
  - land vehicles and boats: drive stick, drag to aim the turret, FIRE, ALT fire, SMOKE, BOOST, CAM, WPN,
    EXIT, seats S1-S3;
  - jets and helicopters: the stick is throttle and rudder, the right side is a flight stick (holding it
    keeps pitching and rolling; FIRE and ALT steer too), THR locks the throttle, FLARES, BOOST, LOOK,
    CAM, EJECT;
  - squad and commander: COMMO and SQUAD open the commo roses (drag the button to choose), CMDR opens
    the commander screen, CHAT; MORE opens the rest (weapon slots 1-9, seats F1-F8, create squad,
    accept/decline, all/team/squad chat, 3D map, drop kit, console);
  - the spawn screen, the commander screen and the other in-game screens: tap where you want to click;
    R-CLICK makes the next tap a right click (commander orders), ZOOM +/- zoom the map;
  - menus: touch is the mouse; KEYS opens the keyboard.
  The launcher sets look and flight stick speed, button size and visibility, the crouch toggle, the
  flight stick direction and vibration.
- Voice chat plays other players but does not record: the app has no microphone permission.
- Log for bug reports: Android/data/io.github.sami16kazah.openbf2/files/openbf2.log

## Game data

This repository contains no game files. You need your own Battlefield 2 installation (version 1.50).
The port reads the game data from your device.

## Build (Linux PC, for testing)

```bash
git submodule update --init
git -C engine apply ../patches/0001-gles-native-device.patch
tools/build_linux_gles.sh
```

Both build scripts use podman and the engine's own `tools/linux/Containerfile`.
