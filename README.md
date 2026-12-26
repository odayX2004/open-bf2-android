# OpenBF2 for Android (Mobile Performance & Battery Fork)

An optimized Android fork of [sami16kazah/open-bf2-android](https://github.com/sami16kazah/open-bf2-android) (based on the open-source [OpenBF2](https://github.com/kr4uzi/OpenBF2) Battlefield 2 engine), rendering through OpenGL ES 3 for mobile GPUs without Vulkan 1.2+ or desktop BC/S3TC texture compression.

This fork focuses on **sustained stability, battery life, thermal control, launcher usability, and Mali-G52 / mid-range ARM64 optimizations**, tested for long sessions on **Samsung Galaxy A32 4G (Helio G80 / Mali-G52 MC2)** alongside a compatible baseline build for devices like **Redmi 15 4G**.

---

## Fork Highlights & Improvements

### 1. Device-Targeted Builds & Build Identity Badge
* **Galaxy A32 / ARMv8.2-A build (`BF2_ARMV82=1`, default):** Compiled with `-march=armv8.2-a+fp16 -mtune=cortex-a75` for phones with ARMv8.2-A + FP16 support.
* **Redmi 15 / Baseline build (`BF2_ARMV82=0`):** Compiled for universal `ARMv8.0-A` compatibility on devices without ARMv8.2-A / FP16 extensions.
* **Header Build Badge:** The launcher clearly displays the active build profile (`ARMv8.2-A + FP16 · Galaxy A32` or `ARMv8.0-A · Baseline (Redmi 15)`) and build commit under the title so APKs are never mixed up.

### 2. Redesigned Tabbed Launcher (`SetupActivity`)
* Organized into 4 clean tabs: **Play**, **Performance**, **Controls**, and **Online & Data**.
* Live **configuration summary bar** showing mod, FPS cap, resolution, graphics preset, bot count/skill, active preset, and overlay status.
* Built-in **`ⓘ` help dialogs** explaining every option's gameplay, performance, and battery impact.
* **Quick Presets:** One-tap **Battery Saver**, **Balanced**, and **Performance** profiles.

### 3. Performance, Thermal & Battery Controls
* **Frame Rate Limit (`30` / `45` / `60` / `Unlimited`):** Precision monotonic `clock_nanosleep` frame pacing with swap interval 0 (`OPENBF2_MAX_FPS`), eliminating screen-refresh double-waiting and keeping 30 FPS rock-steady.
* **Render Resolution Selector:** Choose fullscreen render height (**`720p`**, **`576p`**, **`540p`**, **`480p`**, or **`360p`**) scaled cleanly to your phone's aspect ratio with near-fullscreen blit snapping.
* **Low-Power Audio (`OpenAL Soft` + `SDL`):** Generates an optimized `ALSOFT_CONF` (`resampler = linear`, `hrtf = false`, `period_size = 1024`, `periods = 3`) alongside `SDL_ANDROID_LOW_LATENCY_AUDIO=0` to reduce audio mixing CPU load and prevent crackling in heavy combat.
* **Optional In-Game Performance Overlay:** Toggleable live overlay displaying **`FPS | Frame Time (ms) | Battery Temp (°C) | Resident RAM (MB)`**, pausing cleanly when the app goes to the background.

### 4. GLES3 Renderer & Touch UI Efficiency
* **GLES3 Driver & Tile-GPU Optimizations (`GlesBridge.cpp`):**
  * Persistent GL shader program binary disk cache (`XDG_CACHE_HOME`).
  * Depth attachment invalidation (`glInvalidateFramebuffer`) before backbuffer blit to avoid wasted tile memory writeback on Mali TBDR GPUs.
  * Removal of mid-frame `glFlush()` stalls inside occlusion query polling (`occlusionResult`).
  * Full GLES state caching (`currentFbo`, `lastFboKey` fast-path, bound samplers, viewport, depth range, vertex attribute enable bitmasks, and one-time `glFrontFace(GL_CCW)`), cutting per-draw CPU overhead.
* **Touch Overlay (`FpsPad`) Power Reduction:**
  * Dirty-state hashing (`visualState()`) skips redundant `invalidate()` redraws when the HUD is idle.
  * Continuous stick/tilt polling aligns with the selected frame-rate limit instead of waking the UI thread at 90 Hz unnecessarily.
  * Pause-aware lifecycle handling stops background UI polling while minimized.

### 5. Automated GitHub Actions Builds
* **A32 / Default APK:** `.github/workflows/build-apk.yml` (`BF2_ARMV82=1`).
* **Redmi 15 / Baseline APK:** `.github/workflows/build-redmi15-apk.yml` (`BF2_ARMV82=0`).
* Caches source archives and compiled dependencies separately; CI restores a signing key only from the optional
  `ANDROID_KEYSTORE_B64` secret (keystores are not cached).

---

## Status

The Android fork now includes the upstream `v2026.12.26` base and its optional Project Reality: BF2 1.9 mode. Fork features remain: device-targeted builds, a tabbed performance launcher, render-resolution and frame-rate controls, live performance overlay, and optimized GLES rendering.

The APK builds with `tools/build_apk.sh` and runs menus, singleplayer, and co-op with bots at 16, 32, and 64 players on Battlefield 2 and Special Forces maps, as well as touch, gamepad, mouse, and keyboard controls. Large maps play reliably, including whole-map 64-player layers from community packs.

Tested on phones:
- Long singleplayer/bot sessions (tested 58+ minutes continuously at locked 30 FPS with zero errors on Galaxy A32 4G / Mali-G52 MC2).
- LAN between two phones, and between a phone and a PC both ways (see [LAN games](#lan-games)).
- Internet play through OpenSpy: logging in, the server list, and joining public servers once the original map files are added (see [Online play](#online-play-openspy-bf2hub)).
- Other mods added with the launcher's **Add mods** (Desert Conflict Xtended, Alpha Project).

Progress and the reasons behind each renderer fix are in [docs/gles-backend.md](docs/gles-backend.md). The iPhone port of the upstream engine and app is a separate repository: [open-bf2-ios](https://github.com/sami16kazah/open-bf2-ios).

Known problems:
- Servers that require PunkBuster cannot be joined: PunkBuster's client is a Windows program with no Android version. The server list's Punkbuster column and filter show which servers need it.
- BF2Hub: its services answer, but logging in and joining are not tried yet, and it may not accept new accounts.
- Hosting an internet game from the phone ("Create Local makes internet games") is not tried yet; it needs the router to forward the game's ports to the phone.
- Players need the same game files and app version for LAN games (see [LAN games](#lan-games)); a phone that went through older app versions can differ from a fresh install in its map archives, and is then turned away as "modified content".
- Helicopter tilt mode and altitude hold may still need tuning.
- Bots in boats, on maps whose navigation data has no boat route type (Gulf of Oman, Sharqi Peninsula, Zatar Wetlands, and Devils Perch, Ghost Town and Mass Destruction in Special Forces), plan with the tank routes, so they may not find a way across water.
- Voice chat's recording (TALK, LEADERS) is new and not tried in a game yet.
- Jets' second seat (the weapons officer of the F-15E, Su-34 and Su-30MKK): it now always has FIRE and CAMERA (the right button, which turns the laser camera on); the log names the controls each seat got (`[touch]`). A lighting or texture fault inside the jet cockpit is reported and not looked at yet.

---

## Installing

1. Build the APK (see [Building the APK](#building-the-apk)) or download the artifact for your device from **GitHub Actions**, and install `OpenBF2.apk` on the phone (or run `adb install -r out/android/OpenBF2.apk`). The phone needs Android 9 or newer and a 64-bit (`arm64`) processor.
2. Start OpenBF2. The launcher asks for your own Battlefield 2 1.50 installation:
   - copy its folder (the one holding `mods` and `python`) to the phone and choose it; about 4 GB are copied into the app, and Windows `.exe`/`.dll` files are skipped;
   - or, from a PC over USB, copy `mods`, `python`, `Settings` and `pylib-2.3.4.zip` to `Android/data/io.github.sami16kazah.openbf2/files/game`.
3. After the import the launcher generates the bot layers for every map and shows its progress.

A newer APK installs over the older one when it is signed with the same key. Locally, the build keeps its key in
`out/android/dotandroid`; CI uses `ANDROID_KEYSTORE_B64` when configured.

---

## In the app

- **Recommended settings for Galaxy A32 4G (Helio G80 / Mali-G52):** `30 FPS` limit (with Samsung screen smoothness set to Standard 60 Hz), `540p` or `576p` render resolution, `Low` or `Medium` graphics, and `Low-Power Audio` enabled.
- **Bots:** Singleplayer and co-op games you host (LAN or internet), on every map at 16, 32 and 64 players. BF2's own navigation data for bots covers only each map's 16-player area, so on the original maps 32/64-player bot games play the 16-player area (its border included) with more bots. Community map packs that bring navigation data for the whole map keep their own 32/64 layers when added with **Add maps**.
- **Add maps (launcher):** Pick a folder on the phone that holds maps (folders with a `server.zip`, such as a pack's `Levels` folder). Each map replaces the one of the same name once its copy is complete, and then gets its bot layers.
- **Add mods (launcher):** Adds any mod to the game folder's `mods/`, then lists it in the launcher's mod choice. Pick either a folder or a `.zip` / zip-based self-extracting `.exe` (such as Desert Conflict Xtended). Inno Setup installers must be unpacked on a PC first (`innoextract setup.exe`, e.g. Alpha Project 0.2).
- **Mod repairs when Play is tapped:** A mod without its own bot scripts gets Battlefield 2's, and a Python folder inside a mod's Python packages that lacks `__init__.py` gets an empty one.
- **Graphics quality:** Because mobile GPUs lack native DXT (S3TC) support, textures are unpacked on load. **Medium** (default) loads textures at half resolution (quarter memory), **Low** at quarter resolution, and **High** loads full textures.
- **Weapon spread (launcher):** Scales your own weapon spread between 25% and 100% (100 = unchanged) in games the phone hosts; bots keep their normal spread.
- **Touch controls that follow what you are doing** (only what works right now is shown; `MORE` holds every other key, plus `EDIT HUD` to customize layout):
  - **On foot:** floating move stick (push all the way for sprint), drag right side to look, `FIRE` (slide to aim while firing), `AIM`, `JUMP`, `CROUCH` (hold or swipe down for prone), `WPN` (tap = previous weapon, hold = weapon fan); contextual `RELOAD`, `ENTER`, `PICKUP`, `SPOT`, and tappable minimap.
  - **Skydiving / ladders / ziplines:** automatic `CHUTE` button, glide steering under canopy, and climb/`LET GO` on ladders/ziplines.
  - **Land vehicles and boats:** drive stick (or optional `GAS`/`BRAKE` pedals), right-side turret aim stick (or drag mode), `FIRE`, `MG/TOW/ALT`, `SMOKE`, `WPN`, `CAM`, `SEAT`, and hold-to-confirm `EXIT`.
  - **Jets:** throttle + afterburner + rudder on left stick, flight stick on right, `FIRE`, missiles/bombs, `FLARES`, `LOOK`, hold `EJECT`.
  - **Helicopters:** tilt mode on by default (right stick leans and self-levels to hover; left stick controls climb rate and yaw; optional `UP`/`DOWN` pedals mode).
  - **Locks:** lift left thumb in the top ring for `RUN`, `CRUISE`, or `THR`.
- **Gamepad, mouse and keyboard:** Left stick move (click: sprint), right stick look/aim, `RT` fire, `LT` aim, `A` jump, `B` crouch, `X` reload, `Y` enter/exit, `LB` radio, `RB` next weapon, `R3` camera, d-pad prone / pickup / squad orders / map, `Start` menu, `Select` scoreboard. Launcher **Touch controls** can be set to `Shown`, `Auto` (default), or `Hidden`.
- **Log for bug reports:** `Android/data/io.github.sami16kazah.openbf2/files/openbf2.log` (previous run: `openbf2.prev.log`, plus up to 3 preserved `openbf2.crash-<date>-<time>.log` files). Tagged lines include `[level]`, `[AI]`, `[bots]`, `[lan]`, `[join]`, `[content]`, `[heli]`, `[touch]`, `[android]`, and `[crash]`.

---

## LAN games

- **Host:** `Multiplayer > Create Local` (Co-op for bots), or a singleplayer game. Both appear in the LAN lists of players on the same Wi-Fi (UDP query port `29900`, game port `16567`).
- **Join:** `Multiplayer > Join Local > Update Server List`, pick the game and `Join Server`, or `Connect to IP`.
- **CD key:** A random key is generated per install (accepted by LAN servers). You can enter your own 20-character keys for Battlefield 2 and Special Forces in the launcher's **Online & Data** tab.
- **Files:** Joining players must match the host's map archives (same map packs and app version).

---

## Online play (OpenSpy, BF2Hub)

- Choose **OpenSpy** (default), **BF2Hub**, or **Off (LAN only)** in the launcher's **Online & Data** tab.
- **Original map files:** Public servers verify map checksums against DICE's original `server.zip`. On a PC, run:
  ```bash
  tools/retail_levels.py --install "<BF2 folder>"
Copy out/retail-levels/OpenBF2-online-maps.zip (~220 MB) to the phone and import it using Import original online map files in the launcher (stored as server_retail.zip per map while keeping your local bot layers for hosted games).
Hosting on the internet: Enable Create Local makes internet games in the launcher (requires Wi-Fi and router port forwarding for UDP 16567 and UDP 29900; mobile carrier NAT cannot host).
Game data
This repository contains no game files. You need your own Battlefield 2 installation (version 1.50). The port reads the game data from your device.
Building the APK
Bash
The build runs inside podman (or docker). The first run builds the bf2-android-build container image, downloads the Android SDK/NDK, and compiles third-party dependencies (SDL3, openal-soft, openssl, libjpeg-turbo, libpng). tools/build_apk.sh native rebuilds only the native libraries, keeping unstripped symbols in out/android/symbols.
The engine submodule stays pinned at upstream's commit; any engine patches are stored in patches/0001-gles-native-device.patch.
Build on a Linux PC (for testing)
Bash
