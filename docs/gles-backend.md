# OpenGL ES renderer for the Android port

## Why

The target phone (Galaxy A25, Mali-G68, Samsung driver 32.1.0) has Vulkan **1.1** only, no BC (DXT)
texture compression, no 64-bit shader integers and no robustness2. OpenBF2's Linux client draws through
DXVK Native 3.1 (Vulkan 1.4), which cannot run there. The phone's OpenGL ES 3.2 driver is mature, so the
port draws the engine's Direct3D 9 calls through OpenGL ES 3.

## Design

OpenBF2's macOS client does not use DXVK: `engine/Code/BF2/Platform/Gfx/Metal/` implements the engine's
Direct3D 9 subset natively. It is split into

- the **device layer** (plain C++): `Device.cpp`, `FFVertex.cpp`, `Resources.inc`, `StateCache.inc`,
  `Shaders.inc`, `DeviceState.inc`, `DeviceResources.inc`, `DeviceDraw.inc`, `DeviceFallbacks.inc`,
  `FixedFunctionDraw.inc`, `RefTrace.inc` — state tracking, resources, draws, fixed-function emulation;
- the **bridge** (Objective-C++/Metal): `MetalBridge.h`, `DrawBridge.h`, implemented by `MetalBridge.mm`
  with `StateMapping.inc`, `ResourceBridge.inc`, `ShaderPrebuild.inc`, `DrawBridge.inc`, `MenuBridge.inc`.

The port reuses the device layer on Linux/Android and adds an OpenGL ES 3 implementation of the bridge
(`gles/GlesBridge.cpp`, namespace `bf2metal`). Shaders: MojoShader `glsles3` output instead of `metal`,
with the same patches `Shaders.inc` makes to the Metal text (alpha test, fog, sampler kinds, LOD bias,
viewport fix-up), done on GLSL.

- BC1/2/3 textures are unpacked to RGBA8 on upload (the A25 has no S3TC); the bridge reports BC support
  so `Direct3DCreate9` accepts the device.
- The back buffer is an offscreen colour + depth texture pair; `present` blits it to the window
  (y-flipped) and swaps. Readbacks, StretchRect and copies then work on textures uniformly.
- SDL3 creates the window with `SDL_WINDOW_OPENGL` (ES 3.x context) instead of `SDL_WINDOW_VULKAN`.

Build switch: `-DBF2_LINUX_GLES=ON` (with `BF2_LINUX_CLIENT=ON`) links the device layer + GLES bridge in
place of `bf2_dxvk_forward`; D3DX (`bf2_dxvk_d3dx`) and the effect facade stay.

## Testing on the PC

The baseline DXVK client runs on the PC (`tools/build_linux_baseline.sh`); reference shots are in
`reference/` (menu, Gulf of Oman loading, spawn screen). The GLES client is tested the same way through
Mesa's OpenGL ES 3.2 and compared with those shots before anything runs on the phone.

## Android build

`tools/build_apk.sh` (podman image `tools/android/Containerfile`, NDK r27, API 28, arm64-v8a):
`tools/build_android_deps.sh` cross-builds SDL3, OpenSSL (libcrypto), libjpeg-turbo, libpng, OpenAL Soft,
vkd3d-shader and MojoShader; the engine is configured with `BF2_LINUX_CLIENT` + `BF2_LINUX_GLES` and
`CMAKE_SYSTEM_NAME=Android` treated as Linux. The client is `libbf2_client.so`, entered by SDL3's
activity through its plain `main`. Android-only shims live in `android/compat` (a no-op `curses.h`, a
`pyconfig.h` override for arm64 bionic) and `android/jni` (working directory, in-game query).

## MojoShader glsles3 fix-ups (gles/GlslPatch.inc)

- vs_1_x `oFog` is declared `vec4 io_11_1` but written as a scalar: it becomes the float `io_11_0`.
- vs_1_x `mov a0, r` assigns a float to `ivec4 vs_a0`: wrapped in `int(floor(...))` (D3D9/Wine SM1).
- ps_1_1-1_3 texture coordinates are copied in a global initialiser from an undeclared `io_5_N`:
  declared as inputs and copied at the start of `main`.
- Vertex inputs are `vs_vN` (the device expects `vN`); VPOS reads the `vposFlip` uniform (1, 0).
- vs_3_0 fog outputs (`dcl_fog oN`) are scalar writes to a vec4 varying: same treatment as vs_1_x.
- `sampler3D` gets `highp` (no default precision in GLSL ES).
- ps_1_4 reads `ps_tN` without declaring it: declared as the `io_5_N` input; ps_1_1-1_3 dependent reads
  alias the writable `ps_tN` copy to the input: the alias is dropped.

## Phone GPUs (Mali) - what differs from Mesa on the PC

- Undefined registers: GLSL ES leaves globals without an initialiser undefined when `main` starts, and
  MojoShader declares every temporary that way (`vec4 vs_r0;`); BF2's hand-written vertex programs write
  registers and outputs a component at a time. Mesa starts them at zero (as D3D9 hardware does), Mali
  may not. `GlslPatch.inc` initialises every temporary and vertex output to zero. Checked by patching
  all 922 distinct shaders of a Gulf of Oman run and compiling them with glslang. (This did not cure
  the broken vehicles; the next point did.)
- Bone indices: vs_1_x shaders (what Low and Medium graphics use for vehicles and soldiers) load the
  address register with `mov a0`, which D3D9 floors. The index comes from D3DCOLORtoUBYTE4
  (`x * 255.001953`, minus its fraction, times 3): exact when every instruction rounds, but Mali fuses
  the multiply into the subtraction, so bone 1 came out as 2.9999998 and was floored to register 2.
  Every part but the first read a mixed-up matrix: a tank showed its hull (bone 0) and lost the rest
  to streaks, soldiers and cars broke up and flickered. High graphics uses vs_2_0+ shaders, whose
  `mova` rounds to nearest, and looked right. `GlslPatch.inc` floors `x + 0.001`. All 354 vertex
  shaders of the run patch and compile with the NDK's glslc.

- Precision: MojoShader writes `precision mediump int` and leaves samplers at GLSL ES's default `lowp`.
  Mali runs both at 16 bits (Mesa ignores precision), so float textures (shadow-map depths, glow
  targets) came back at half precision. `GlslPatch.inc` puts float, int and every sampler type at
  `highp` in both stages, and writes `gl_PointSize` (undefined otherwise).
- No full GPU waits: the device's `waitIdle` (buffer locks without DISCARD/NOOVERWRITE, ProcessVertices)
  waits for nothing here, because buffers are CPU copies handed over with `glBufferData`; event queries
  (the renderer's frame throttle) poll a `glFenceSync`. Both were `glFinish`, which ran CPU and GPU in
  turn every frame and split a tiled GPU's render passes.
- Occlusion: the renderer stamps a result with the frame it reads it in and culls terrain patches that
  report nothing. Results that arrive more than a frame late count as visible, so terrain coming into
  view is never culled from an old answer.
- Dithering is off (D3D9's default).
- The log names what the driver refused or ran out of: GL errors (at most 64), texture storage
  failures, the GPU limits and the fragment shader's float precision at start.

## Where a frame's time went

Measured with a sampling profiler on the PC build (Project Reality, Gaza, 48 bots); each point was several percent:

- GL state is set only when it differs from the last one set (`gs::` in `GlesBridge.cpp`; `BF2_GLES_NO_CACHE=1` turns
  that off), and a program's constants only when their bytes changed.
- An effect's `CommitChanges` sends the parameters changed since the last apply, as D3DX does; `BeginPass` sends all
  (`Effect/Runtime.cpp`). `BF2_FX_RESEND=1` is the old way, `BF2_FX_VERIFY=1` compares both on every apply.
- Dynamic buffers upload the bytes written since the last draw, not the whole buffer. The text and HUD code appends
  264 bytes at a time to a buffer of a megabyte: 8.5 MB a frame before, 0.2 MB now.
- A draw with the states of the one before takes its mapping (`DeviceDraw.inc`).
- Stalls: grass around the player after a jump of the camera is built over several frames, nearest first
  (`UndergrowthSystemRender.cpp`); script searches for objects use a list kept until an object is made or removed
  (`py/Objects.cpp`) instead of a sorted copy of all objects per search.

`[GLES] [perf]` in the log sums up every 10 seconds.

## Status

- [x] Baseline DXVK client on the PC with the player's data (menu, Gulf of Oman with bots)
- [x] Device layer compiles on Linux with a stub bridge (the client reaches `bf2metal::createAdapter`)
- [x] Bridge written: frame/present/clear, formats (DXT unpacked), textures, buffers, layouts, states,
      programs (GLSL ES 3 via MojoShader `glsles3` + `gles/GlslPatch.inc`), draws, occlusion
- [x] Fixed-function vertex/pixel generators emit GLSL (FFVertex.cpp `vertexGlsl`, DeviceDraw.inc)
- [x] Menu renders on the PC through Mesa OpenGL ES 3.2 (login screen, video background, fonts)
- [x] In-game rendering on the PC (Gulf of Oman with bots: world, spawn screen, HUD)
- [x] MojoShader GLSL: SM1.4 TEXCRD/TEXLD (patches/mojoshader-glsl-sm14.patch, ported from OpenBF2's
      Metal profile); the ATI shader path (adapter reports AMD, as under DXVK)
- [x] Android build: out/android/OpenBF2.apk (NDK arm64, SDL3, data import, touch controls, crash log)
- [x] Android: runs on the phone (Galaxy A25, Android 16, Mali-G68): menus, singleplayer and co-op with bots
      at 16/32/64 players, Battlefield 2 and Special Forces, touch controls. Special Forces singleplayer
      bots, which earlier died right after spawning, spawn and fight on the build with the route-finder
      fixes below (reported from the phone; which change fixed it was not isolated).
- [x] Bots on every map size: co-op 16/32/64 and singleplayer sp2 (32) / sp3 (64) layers from the conquest
      layouts; conquest 32/64 ship empty AI strategic areas, so they are generated from the control points
      (tools/map_sizes.py on a PC copy, MapSizes.java on the phone at import).
      Up to v6 the generated areas were numbered 601, 602, ... instead of each control point's own
      `ObjectTemplate.controlPointId`. The engine drops an area whose control point does not exist
      (`[AI] Skipping strategic area ...: control point 601 is missing`), the strategic AI then has no
      area and never gives a bot a spawn point: at 32/64 players every bot stayed dead, in Battlefield 2
      and Special Forces alike. (The earlier "tested at 32" runs captured the scoreboard before the player
      spawned, when retail keeps every bot dead anyway.) v7 writes the real ids, replaces the files an
      earlier version generated and the empty 32/64 layouts Dragon Valley and Highway Tampa ship, and
      repairs an imported copy at the next launcher start. Checked offline on every level archive (the
      Java and Python generators, read back as the engine reads them): 148 of 151 layers resolve every area
      to a placed control point; the rest are Kubra Dam (no navigation data, so no bots) and the retail
      Highway Tampa singleplayer 16 layer, which names control points it does not define.
      v9: on the phone the bots then spawned at 32/64 but could not move. The shipped AIPathFinding
      navigation data covers only the 16-player area, and the 32/64 conquest layouts reach far outside it
      (regenerating it needs the Windows BF2 Editor). 32/64-player bot layers now copy the level's
      16-player bot layout (sp1/16 or gpm_coop/16 with DICE's areas; conquest 16 with its own or generated
      areas otherwise), so more bots play the area they can move in. Generated areas are written on layer
      1, because AIStrategicObjectManager::addNeighbour links areas only within one layer. Checked offline
      on every level archive (Java and Python): 82 of 96 bot layers copy a hand-made 16-player layout,
      4 keep DICE's 32-player areas (Taraba Quarry, Zatar Wetlands), 8 use conquest 16 with generated
      areas (Highway Tampa, Mashtuur City), Kubra Dam has no navigation data; a second pass changes nothing.
      v10: a 32/64 bot layer that came with the level or an addon is never replaced. Community 16/32/64
      singleplayer packs bring navigation data for the whole map (one pack's Gulf of Oman: 3.3 MB of
      infantry navigation against retail's 0.7 MB, and an sp3/64 layer whose combat area is the whole
      1.19 km² map, where retail sp1/16 gives ground forces 0.10 km²); the launcher's Add maps copies such
      a pack into the game and runs the same step on each map.
      v11: the desc edited is Info/<level>.desc (FuShe Pass and Dalian Plant ship a second
      <level>_AI.desc, which v10 could edit instead, leaving 32/64 out of their menus), and a pack's co-op
      layout that only repeats conquest's without areas gets the best bot layer in the first pass (v10 kept
      it with generated areas, and a second pass then swapped it). Checked offline, Java and Python: the
      30 retail levels give byte-identical archives and descs in both (bar number formatting in generated
      areas), a second pass changes nothing, and on top of v10's output only those two descs change; on
      five maps of the pack every layer the pack brings is kept and a second pass changes nothing.
      The launcher stamps each level's server.zip (length and time, in .mapsizes-levels): a map added or
      replaced since the last pass (copied over USB, or with Add maps) gets its layers at the next start.
      Checked offline: a pack map copied over a retail one and a new map are each processed alone, a
      start with nothing new processes nothing, and the result equals one full pass.
- [x] Bot route-finder crash on whole-map layers (engine patch, ClusterNodeManager::findBestPortalAndCost).
      When getNeighbourOfNode has tried a cluster's last portal it steps one further and asks for that
      portal's neighbour before its own bound check; retail reads the record after the cluster's block
      and throws the answer away. For the graph's last cluster and last cost type that record is one
      past the end of the portal array. Windows reads heap memory there; Android's allocator (Scudo)
      places a large block against a guard page, so the read faults. Seen after a minute on the pack's
      Gulf of Oman sp3/64 (fault address page + 0xC, the neighbour field of a record starting on the
      page): Vehicle.clb is 7444 records (148,880 bytes, a multiple of 16, so the array ends on the page);
      cluster 1087, the last, has 4 portals at 7436, and with cost type 1 (ArmedCar) portal 4 is record
      7444. Infantry.clb has the same case (cluster 2073, cost type 0, record 8854). The function now
      answers "no portal" for an index at or past the cluster's portal count; every caller discards the
      answer for such an index, so routes are unchanged. Tested on the phone: no crash since.
- [x] Bot boats on maps without a boat cost type (engine patch, AIPathfinding::MapContainer::init). Each
      route map lists its cost types in the level's ai/AI.ai (`aiPathfinding.map.addVehicleForClusterCost`),
      and each vehicle type maps to one (AIBehaviours.ai: Boat and LandingCraft to LandingCraft). Retail
      takes `find(...)->second` without comparing it to `end()`; in this build that reads the saved return
      address next to the map on the stack, so a bot steering a boat (boat_rib: Vehicle map, LandingCraft)
      on a map whose Vehicle graph lists only Tank and ArmedCar would search with a cost type in the
      thousands. A vehicle type the map has no cost type for now uses the map's first one, and the load
      prints `[AI] Vehicle map has no route cost type for Boat, Infantery, LandingCraft; they use Tank's`.
      Checked offline on every level archive (29 Battlefield 2, 8 Special Forces, the 27-map pack): the
      maps whose bot layers place boats without a LandingCraft cost type are Gulf of Oman (coop 32/64,
      sp2, sp3), Sharqi Peninsula and Zatar Wetlands (the same layers), and in Special Forces Devils Perch,
      Ghost Town and Mass Destruction (in their conquest layouts, which bot layers can be made from).
      The same check found no other problem in the .clb graphs: every file reads whole, the cost types in
      the file match AI.ai, no 16-bit offset wraps, and the only out-of-range neighbours (Great Wall,
      Sharqi Peninsula) are the 0xFFFF "no neighbour" mark, which every reader compares or checks.
- [x] Commo rose on touch (FpsPad): BF2 sends a rose item only on a left click while the rose is open (its
      buttons act on GIOk, which Controls/Common.con maps to mouse button 0); letting go of Q / T only closes
      it (BF2HudManager's commonTail resetRadio). The pad let go of Q without a click, so no radio message
      and no spot was ever sent. Lifting SPOT / ORDERS / SQ ROSE now keeps the key down until the rose
      shows, sends the steering it held back, clicks LMB after the pointer has moved, then lets the key go;
      a still tap clicks the centre item (spotted). Touches that start while the rose hides the controls act
      when it goes, and a finger press during a tap's minimum hold is a press of its own (quick FIRE taps
      each fire a semi-auto or bolt-action shot).
- [x] Weapon spread option (launcher; engine patch, DeviationComp/SoldierDeviationComp/SimpleDeviationComp):
      BF2_SPREAD (25-100 %) scales the deviation of human players' weapons in games the phone hosts, never on
      another server; bots keep theirs. Why LMGs and snipers feel worse than Special Forces: their soldier
      deviation adds speedDev 3 (assault rifles 1) whenever a move input is held (|throttle| or |yaw| over
      0.01, not the actual speed), and the snipers' minDev is 5, so moving (or the RUN lock) while firing
      keeps them at their widest.
- [x] LAN join: the LAN list worked (the engine's ServerBrowser listed the phone's game; [lan] log lines),
      but every join left the server about 0.2 s after connecting. GameClient::handleChallenge answers the
      server's challenge with the CD key from the registry (HKLM\...\Battlefield 2\ergc; on Linux and
      Android the file Registry.con in XDG_DATA_HOME/OpenBF2) and disconnects with reason 7 when there is
      none (OpenBF2's retail fix for the shipped crash). The app now writes a random key per install for
      Battlefield 2 and Special Forces (CdKeys.java); a LAN server's authentication accepts any key. With
      a key, OpenBF2's PC client joined the phone's Gulf of Oman conquest 64 game and loaded the map.
      [join] log lines name each step (menu join, disc check, profile, network join result, the server's
      disconnect code).
- [x] Content check against the host's own files (engine patch, GameServer::init / onContentCheckEvent): with
      DICE's fingerprint lists the server compares each client's misc, archive and level hashes with them and
      kicks a mismatch (disconnect 27, "modified content"); the phone's levels never match (MapSizes adds to
      server.zip; community packs). Switching the check off let a PC with other files load the phone's game
      and then stop on "Template id 5752 not found". Now the check is always on in a game the port hosts,
      and a client whose hashes equal the host's own (a ChecksumContext over the host's archives for the
      map's challenge ordinal, computed at the map's first check and kept) is valid too; [content] lines
      say which part differed. MapSizes writes its entries with a fixed date, so phones that processed the
      same files with the same version match; MapSizes appends to server.zip, so a phone with an older
      upgrade history can differ from a fresh install.
- [x] Helicopter controls (FpsPad): the left stick pulses A/D (yaw) in proportion to the push (420 ms period,
      at least the shortest press, held from 85 %; dead zone 0.30; the minor axis dropped when a push is
      mostly one way). Tilt mode (on by default): the engine publishes the vehicle's pitch, roll and height
      (BF2HudManagerUpdate.cpp: forward.y and right.y of the absolute transformation, world Y); the right
      stick sets the wanted lean (15 degrees at full stick by default) and a released stick levels it. The
      correction works in two steps, so heavy transports and light attack helicopters both settle: the lean
      error asks for a turn rate (2 deg/s per degree, at most 35 deg/s) and the input pushes until the
      measured rate matches (input 1.0 per 45 deg/s of rate error, capped at 0.8). A simulation with the
      pad's 20 Hz attitude samples settles without overshoot for torque-driven and rate-driven responses
      over a wide range of strengths. Altitude hold: the left stick's up/down sets a climb rate (up to 8 m/s,
      centred holds the height) and W/S are pulsed from the vertical-speed error (held at 2 m/s off).
      Direction: mouse down lowers a helicopter's nose (flown on the phone: with the opposite assumption a
      pull made it dive and flip); every helicopter wires PIPitch / PIRoll to its rotor heads the same way
      (usthe_uh60, the_mi17, chthe_z8, ahe_ah1z, ahe_havoc, ahe_z10 tweaks), so the direction is fixed (an
      earlier automatic direction check could turn an axis round on a slow transport's late response).
      Beyond 60 degrees the stick is a plain rate stick until the helicopter is within 15 degrees of level.
      While flying, the log gets one [heli] line a second (lean, wanted lean, rate, input, climb rate) for
      tuning.
- [x] Gamepad, mouse and keyboard (FpsPad, GameActivity): a mouse's touch-style events (TOOL_TYPE_MOUSE) are no
      longer taken by the touch layer, so SDL gets them (clicks in menus; in game SDL's relative mode
      captures the pointer). Gamepad buttons, sticks and triggers are taken in GameActivity before SDL (so
      the engine's NativeGameControllerDevice, which BF2's default controls do not bind, never sees them)
      and FpsPad turns them into the keys and mouse it already sends, by situation and with its own press
      engine (owner OWN_PAD): W/A/S/D from the left stick, the right stick as a rate stick at the touch
      sticks' rates (or the tilt mode's target in a helicopter), LMB/RMB from the triggers, and the pointer
      in menus and HUD screens. Touch controls: Shown, Auto (hidden while a gamepad, mouse or non-virtual
      keyboard is used, until a finger touches) or Hidden (touches go to SDL as clicks). Not tried with a
      real gamepad yet. Mouse clicks in game: while SDL holds the mouse (pointer capture), Android reports a
      click only as ACTION_BUTTON_PRESS / ACTION_BUTTON_RELEASE; SDL 3.4.20's Java passes those actions to
      Android_OnMouse, which knows only ACTION_DOWN / ACTION_UP, so the mouse moved but never fired.
      GameActivity's SDL surface (createSDLSurface) passes them on as down and up.
- [x] Bot count and skill: the launcher writes the documented override block into mods/bf2/AI/AIDefault.ai
      (aiSettings.overrideMenuSettings 1, setMaxNBots, maxBotsIncludeHumans 0, setBotSkill) and
      sv.coopBotCount/Difficulty (tools/bot_settings.py on a PC). Without the override, singleplayer at 16
      forces 16 bots and the menu's profile values win.
- [x] All weapons unlocked: BF2_UNLOCK_ALL=1 turns on ServerGameLogic's unlock-all mode (engine patch).
      Editing unlocks.py does nothing: pers_plrSetUnlocks stores 0 for every slot (a retail defect that
      OpenBF2 keeps).
- [x] Mod import (ModImport, SetupActivity "Add mods"): a picked folder (Storage Access Framework tree) or
      a .zip / self-extracting .exe is searched for mods (folders with a mod.desc, up to 3 levels down; the
      search does not enter a mod). Archive mounts (`mods/<name>/` in ClientArchives.con / ServerArchives.con)
      name the other folders a mod needs; those in the pick are added too, the rest are reported missing.
      A self-extractor is read as a stream: the zip starts at the first "PK\3\4" followed by a plausible
      entry header (known version and method, a name length of 1-1024), since the program in front can hold
      the signature too. Names without the UTF-8 flag are read as Latin-1. A zip read as a stream also
      ends quietly where a cut-short file stops between two entries (ZipInputStream returns no next entry), and
      the first phone import of dconxfull_0.22b.exe lost its last 7 files that way (python/game/stats,
      scoringCommon.py, ServerArchives.con: "No module named stats.stats" when a map started). So the stream
      keeps its last 64 KB, and the import is refused unless they hold the zip's own end record (PK\5\6) with
      as many entries as were read; a mod's stored .zip files carry end records too, so a record counts only
      where its list of entries (offset + size, from the file's or the zip's start) ends right at it. Entries are unpacked into
      game/.adding-mods (paths leaving it are never written; .exe and .dll are skipped) and each mod is
      renamed into mods/ only when complete, the older copy moved away only then; bf2 and xpack are never
      replaced. MapSizes then sets up the new maps, and it and tools/map_sizes.py now find a mod's levels
      folder in any case (dconx has "levels"). Tested on the PC with Desert Conflict Xtended 0.22b
      (dconxfull_0.22b.exe: 456 entries, 1193 MB; dconx plus its dcon): the PC build ran its menu, and
      hosted dcon_el_alamein conquest 16 to a running round. None of its 38 maps has a singleplayer or
      co-op layer, so it has no bots. Not tried on the phone yet.
- [x] Bots in mods made without them (Desert Conflict Xtended, 2026-12-03). Its maps never ran with bots on PC;
      with the port's bot layers, singleplayer crashed in four places, all reproduced and fixed on the PC build
      (out/dcontest: dconx with map_sizes.py layers, +gameMode sp2 +ai 1, joined with BF2_INPUT_SCRIPT):
      - AITemplatePlugInManager/AITemplateManager::create: a duplicate name ("TemplatePlugIn 'UH60Unit' already
        exists": dconx's dcon_uh60l and BF2's usthe_uh60 both define it, as the mod mounts BF2's objects) was a
        fatal Debug Error. It is now a content error (reportContentError, logged once); the code then already
        skips the duplicate (none active, so its property lines do nothing) and the first definition stays.
      - The mod has no AI folder, so the level load ran no AI/AIDefault.ai, AIBehaviours.ai, strategies or
        radio messages. BotSettings now copies the files a mod lacks from mods/bf2/AI when Play is tapped (never
        replacing a mod's own AIDefault.ai).
      - Highway Tampa has GTSData/ but no AI/AI.ai, so ai.init never ran, IAITerrain stayed null and
        AIStrategicArea::init crashed. GTSData holds only the meshes navigation is built from; MapSizes v12 and
        map_sizes.py v12 require AI/AI.ai and AIPathFinding/ (every working BF2, Special Forces and dconx map
        has both) and strip the bot listings (ai="1", co-op, sp2, sp3) from a level without them. Both now find
        Info/ in any case (dconx has "info"; the phone's storage ignores case, Linux does not).
      - AIPathfinding::MapContainer::isValidPosition(island) indexed the island list with 0xFFFFFFFF when an
        area's order position lies off the navigation data (generated 32/64 areas on dconx's Daqing, whose
        navigation covers less than the layout): now not valid, and getControlpointPos tries other points.
      - AITemplate::createObject gave a plain part the unit, armament and control-info plug-ins of a
        control-object template (the TOW Humvee's turret, a RotationalBundle, uses TOWAI), and
        AIObjectArmament::traverseObject, AIObjectUnit::mustBorrowArmament and
        AITemplateControlInfo::initFromObject use the control object unchecked (the mobile and physical
        plug-ins test for it). Such a part now gets the other plug-ins only, with one "[AI] <template> is on a
        part that is not a vehicle" line. Gulf of Oman sp1/16 with 15 bots logs none (BF2's content never hits it).
      - StrategyManager::setPrerequisite / addRequiredPrecedingStrategy / addProhibitedPrecedingStrategy with no
        active strategy were fatal Errors. dconx's Mashtuur City runs "/mods/bf2/ai/AIDefaultStrategies.ai" from
        its AI.ai, and the game runs the mod's copy again, so every second createStrategy fails. Each line is now
        skipped as the code already does, with one "[AI] ... (skipped)" line on stderr (libaidll cannot reach
        the game log on Linux).
      Daqing Oilfields sp2/32 then ran over 3 minutes with 15 bots; some stand still ("[bots] not moving") where
      the generated areas lie outside the navigation data. A sweep of all 16 dconx bot layers (11 maps, sp2/32
      and sp3/64; join, spawn screen, 45 s of play each) found the last two (FuShe Pass sp3/64, Mashtuur City
      sp2/32; the other 14 ran with 15-17 bots). A second sweep on the final build: all 16 run, 15-17 bots each.
- [x] Alpha Project 0.2 (2026-12-03): an Inno Setup installer (setup data 5.4.2), which the app cannot read;
      unpacked on the PC with innoextract 1.9 (in a debian:trixie container, the installer never run) to one mod,
      ap, with its own AI folder and 13 maps, all with AI/AI.ai, AIPathFinding and singleplayer/co-op layers.
      Its python/game/gamemodes has no __init__.py, so Python 2.3 imported no game mode and every map stopped
      with "failed to initialize gamemode" (GameServer.cpp 3822; the import error itself is a type-8 Debug the
      log does not show). ModPython (run on Play) gives a folder with .py files below a package an empty
      __init__.py (folders directly in python/ are left alone); on bf2, xpack and dconx it changes nothing.
      With it, all 28 bot layers (sp1/16, sp2/32, sp3/64; map_sizes.py added Jungle Crash's and The Dam's)
      run with 15-20 bots, and none of the content-error guards above is hit. Its own PostProduction_nv3x.fx
      compiles.
- [x] Typing in the account dialogs (login, retrieve, create: e-mail and passwords, 2026-12-03). Two SDL behaviours
      (SDLHost.cpp, Android only):
      - SDL showed its own screen keyboard when text input started and whenever it restored it, with SDL's
        default type (plain text with auto-correct): Samsung's keyboard kept each word as composing text
        (SDL_EVENT_TEXT_EDITING, which the game ignores) until a space, so nothing without spaces arrived.
      - Closing the keyboard with Back calls SDL_StopTextInput (SDLDummyEdit.onKeyPreIme ->
        onNativeKeyboardFocusLost), after which SDL_SendKeyboardText drops every character, even once the KEYS
        button has opened the keyboard again. A dialog's lower fields lie under the keyboard, so reaching them
        meant closing it: the first field took text, the password fields of Retrieve and Create Account none.
      Now SDL_HINT_ENABLE_SCREEN_KEYBOARD is "0" (only the KEYS button, GameActivity.showKeyboard, shows the
      keyboard: a visible-password field without suggestions), text input starts with the same Android type
      (SDL_PROP_TEXTINPUT_ANDROID_INPUTTYPE_NUMBER), and pumpEvents starts it again whenever it is off (SDL's
      Android driver has no start/stop hooks, so this only lets text through). On the PC build (scripted keys
      and text) the Retrieve Account fields and all four Create Account fields take letters, digits, '.', '-',
      '_', '!' and '@'. Not tried on a phone yet.
- [x] Original map files for internet servers (2026-12-03; GameLogic.cpp chooseServerArchive, OnlineMaps,
      tools/retail_levels.py). The phone joined OpenSpy servers: 185.107.96.22 (Road to Jalalabad) disconnected
      it with notification 27 (reason 11, menu message 6: content check), 5.135.200.138 (Strike at Karkand,
      no check) crashed it with "Networkable already added to network manager, netId=0" (NetworkManager.cpp
      233). The level hash (ChecksumContext pass 2) covers every mounted archive under /levels/ (client.zip and
      server.zip, every tenth 16 KB block from the challenge ordinal plus the size); the hash code was checked
      against bst_archive.md5 (the archive pass, ordinals 0 and 1). The user's install is a repack whose
      server.zip files carry a 16/32/64 singleplayer pack (dates 2025-2026), so none matched archive.md5, and
      MapSizes changes them further. The free BF2 1.50 server (startersclan/docker-bf2:v1.5.3153.0) has the
      retail server.zip of 22 BF2 and 8 Special Forces maps; with the install's client.zip all 28 the install
      has match all 10 ordinals. The four misc files (ClientArchives.con, ServerArchives.con, Init.con,
      GameLogicInit.con) of bf2 and xpack equal the server's. A client that is not hosting mounts
      <map>/server_retail.zip when it gives the same layer as server.zip (both probed for the server's mode and
      maxPlayers) and logs "[level] joining: ...". PC tests with two clients (port 16697): a host with the
      modified Karkand and a joiner with the retail file crashed exactly like the phone; identical files joined
      ("same files as this host"); a host with the retail Karkand and the joiner choosing the retail file
      joined with no [content] line (DICE's fingerprints accepted it). The BF2Hub provider is now
      "*": bf2hub.p.bf2.org with ms14 at battlefield2.master.bf2hub.p.bf2.org: bf2hub.com's hosts answered none
      of the services (the phone showed "the server has not answered"), 5.252.33.100 answers availability,
      gpcm and the list port.
- [x] Internet games from the phone (2026-12-03): the menu has no internet choice (English.utxt: JOIN INTERNET, JOIN
      LOCAL, CREATE LOCAL; "use the dedicated server launcher"), but Create Local applies the profile's
      GameServerSettings (GameServerSettings::apply copies setInternet to sv.internet) and GameServer::init starts
      the internet services when it is on. Online.applyHosting writes the launcher's choice into every profile's
      ServerSettings.con (GameServerSettings.setInternet, and sv.internet in the Default profile) at each start,
      0 when online play is off. chooseServerArchive gives an internet host the retail archive when it gives
      the same layer (a host with the changed archive crashed a client with the original one). PC check with a
      fake availability service on 127.0.0.1:27900 (provider "*": 127.0.0.1, nothing published): "[level]
      hosting on the internet: the retail server archive (gpm_cq 16 ...)". Without a reachable service the
      retail check ends the game: "FATAL ERROR: Your server cannot communicate with the required internet
      backends." Listing by OpenSpy and joins from outside are not tried.
- [x] Online play through a community GameSpy service (2026-12-03/04: on the phone, OpenSpy login with an account
      made in Create Account, its server list, and joins once the original map files were added; BF2Hub not tried). The engine
      already redirects every GameSpy name with a provider file (+onlineProviderConfig, MatchMaking/OnlineProvider.h).
      The launcher's "Online play" (Online.java: Off, OpenSpy, BF2Hub; default OpenSpy) writes
      files/state/OpenBF2/online-<name>.json with "*" set to the service's own domain and passes it. Each domain
      was checked to resolve every name the game looks up: openspy.net all but eapusher and stage-net,
      bf2hub.com all but natneg1-3 and stage-net. The p.bf2.org zones the engine docs suggest lack
      battlefield2.ms14 (the server list) for both. From the PC: OpenSpy's availability check answers available,
      gpcm sends its login challenge, gpsp, ms14 and gamestats accept connections. OpenSpy's statistics
      (servers.json) listed no BF2 servers. tools/linux/client.py takes --online-provider FILE.
- [x] Engine restarts on Android (MacSystem.cpp relaunchExecutable): posix_spawn of /proc/self/exe started the app
      loader, not the game, so every restart (activateMod, activateModAndJoinServer, a new video profile) just
      quit. The command line now goes to BF2_RESTART_FILE (files/restart.args); GameActivity runs in its own
      process (":game"), the launcher stays behind it, and when the game quits the launcher starts it again with
      that command line (GameActivity.takeRestart: the engine's quoting, this screen's size) when it was written in
      the last two minutes. A plain quit returns to the launcher. TouchSettings are saved with commit(), so the
      game process reads them at once. Not tried on a phone yet.
- [x] Orders on the commander and squad leader maps, voice chat, jets' second seat (2026-12-04; not tried on a phone
      yet). The order menus that a right click opens on the map are HUD buttons of about 150x15 units in BF2's
      800x600 HUD (HudElementsCommanderMenu.con: CommanderOrder1 370 20 150 15; HudElementsSquadLeaderMenu.con:
      SquadLeader.sendOrder buttons), some 18 pixels tall on the phone. The touch layer pressed the button 90 ms
      after the finger landed, where it landed, so an order needed a first-touch hit under the finger. Now a HUD
      screen's finger clicks at its lift; once it slides the pointer sits 8 % of the height above it, so the item
      it is on stays visible; a still hold of 500 ms right-clicks (the order menu opens there), and a slide and
      lift from there picks an order. Voice chat: the engine records through SDL (gvSDLAudio.c), and SDL asks for
      RECORD_AUDIO when it opens the recording device, but Android refuses a permission the manifest does not
      declare. The manifest declares it; the launcher's voice setting asks for it, and the touch layer gets
      TALK (B, c_GIVoipPushToTalk) and LEADERS (V, c_GIVoipUseLeaderChannel) hold buttons (A_HOLD). Jets: the
      weapons officer seats (ruair_su34_CoPilot, air_su30mkk_Gunner, USAIR_F15_GuidedMissileController) have
      controlsCategory VCLand, so they get the gunner layout (FIRE when the seat's fire channel has a weapon,
      the right side aims, WPN, CAM); an aircraft gunner seat now always shows FIRE, and each seat change logs a
      [touch] line with the seat, control map, weapon channels and HUD mode.
- [x] Map orders, zoom and panning (2026-12-04, PC checks with scripted input). As squad leader on Gulf of Oman
      (Insert makes the squad), a right click on the spawn screen's map opens the squad leader menu (HUD mode 17
      -> 20; Bf2MenuMapNode::onEvent1 takes GIAltOk, event 21, the right mouse button): ZOOM, ARTILLERY, UAV,
      SUPPLIES, VEHICLE DROP, MOVE, DEFEND, ATTACK, REPAIR, DESTROY, MINE. The in-game big map (mode 2) gives
      no orders. The map zooms on the clicked point (the menu's ZOOM, or N: c_GIMapZoom) and retail has no
      panning; the port adds it: GILeft/GIUp/GIRight/GIDown (events 5-8) move a zoomed squad or commander map
      by a quarter of its view (setViewCenter, clamped). Two right and two up arrows on a zoomed map moved it
      east and north as expected. The touch layer's HUD screens get ZOOM (N) in place of the mouse wheel
      (which the map ignores) and an arrow pad in the right margin; HUD right clicks are logged ([touch]).
      The spawn screen opens on its KIT tab (HUD mode 1), whose map ignores right clicks and N (retail: only
      the SQUAD tab, mode 17, takes orders), which is where the phone's right clicks went. A squad leader's
      right click there now switches to the SQUAD tab and opens the order menu at the point (PC: KIT tab ->
      menu, ZOOM, N, arrows, then MOVE placed the move marker on the zoomed map).
      Aircraft gunner seats get CAMERA (the right button): the weapons officer turns the laser camera on with
      it, and it is neither an alt-fire weapon nor a zoom, so no button had it.
- [x] Commander screen: panning and right clicks (2026-12-04, PC checks at 800x600 and 1560x720 as commander on
      Gulf of Oman: SQUAD tab APPLY, YES (PgUp) to the question, spawn, Caps). The zoomed commander map follows
      the team's overhead camera: BF2HudManager::updateMapPosition re-centres it every frame
      (mapRecenterForCommander), so the arrows' new centre lasted one frame and the map did not move. A left
      click on that map moves the camera to the point (setCommanderCameraPosition, a CommanderCamEvent); the
      arrows now do the same with the new, clamped centre. Zoom 1 moved east by a quarter per press; at zoom 2
      (m_overheadZoomActive, the live overhead camera picture) a quarter of the map's step moved the picture by
      about 8 %, so the step there is three times larger (one press: about 18 m, a quarter of the picture), and
      the picture follows about a second later. A right click on the commander map opens the commander menu
      (mode 15 -> 21: ZOOM, SPOTTED, ARTILLERY, UAV, SUPPLIES, VEHICLE DROP, MOVE, ATTACK, DEFEND, REPAIR,
      DESTROY, MINE) at zoom 0, 1 and 2 and after arrows, at both screen shapes. The touch layer's R-CLICK only
      arms the next tap, which looked like a dead button: it now reads TAP MAP while armed, and arming is logged
      ([touch] R-CLICK waits for a tap on HUD mode N).
- [x] Touch right clicks go straight to the HUD (2026-12-04). The phone log (build 20261204-1540) had a dozen
      "[touch] right click on HUD mode 15" and the commander screen never left mode 15: no right click had opened
      an order menu on a phone, on any screen, though the same click opens it on the PC. The touch layer sent it
      as the right mouse button (SDL onNativeMouse, NativeMouseDevice, the profile's c_GIAltOk binding, then
      Ref2System::setInput's event 21); where that chain breaks on the phone is not known yet. The touch layer
      now calls bf2AndroidHudRightClick (Menu/BF2HudManagerInput.cpp), which gives the HUD event 21 where the
      pointer is, as Ref2System::setInput does for the button (pointerEvent1, pointerEvent2 two frames later),
      after the pointer placement; the button is still pressed when that call is missing. The test script's
      touch X Y [1] command takes the same path (pointer at X Y of the screen, then the direct right click). PC,
      1560x720 (the phone's game resolution), commander screen: the menu opened at zoom 1 and over the live
      camera at zoom 2. Log lines for the next phone run: [controls] (whether the profile binds c_GIAltOk),
      [hud] touch right click, [map] right click (on or off the map, zoom) and [input] right mouse button.
      Two earlier "commander screen closes after a right click" captures were the test's own Escape: a capture
      is saved a little after it is asked for, and the script pressed Escape right after asking.
- [x] Touch layout editor (EDIT HUD) and pedal driving (2026-12-05; not tried on a phone yet). Levels: every
      context has a chain ALL > class > role > seat (classes from the vehicle HUD type, then the category, then
      the seat count: tank, APC, anti-air, jeep, boat, jet, helicopter, emplacement, other; on foot, skydive,
      parachute, ladder and dead take soldier / squad leader / commander as the role; vehicle roles are driver,
      gunner, passenger, with seat numbers for the last two), plus screen > spawn / commander / other and menu.
      Each level stores only what it changes (place, size, hidden, pedals); the most specific one wins. The
      engine publishes no vehicle model (BF2HudManagerUpdate.cpp, the player and context words), so vehicles
      of one class share their levels. The model is TouchLayout.java, pure Java (no android.*), so
      tools/test_touch_layout.sh runs its tests on the host JDK (android/app/src/test/.../TouchLayoutTest.java).
      Copies get every show/hide/gone call of their control (each behind its own finger guard), so they follow
      its action, label and visibility everywhere; added buttons are MORE cells as controls (A_CELL), shown
      where MORE's own grid offers the cell. The file is files/touch-layout.txt: versioned text, written only by
      the game's editor at DONE (tmp + fsync + rename) and deleted by the launcher's reset; it is not in the
      "touch" SharedPreferences, whose stale copy in the launcher process would be written back by commit().
      The editor is drawn and fed by FpsPad: a Dialog would take window focus, SDL would drop relative mouse
      mode, nativeInGame would read 0 and the controls would fall back to MODE_MENU under it. While it is open
      nothing is pressed: releaseAll(true) on entry, which now also clears Key.fresh (a re-press inside a key's
      minimum hold left a fresh bit that pump() later turned into a press owned by a finger with no track, a
      key stuck down until that pointer id lifted again), the poll frozen, the gamepad swallowed, Back taken by
      the editor. Pedals: OWN_PEDAL holds W / S (and Shift for the jet's AB), counted again every frame from the
      fingers on GAS / BRAKE / THR+ / THR- / AB and dropped as soon as the player no longer drives; BRAKE wins
      (BF2 lets W win when both are down); no CRUISE or THR lock; the stick keeps only A / D; a helicopter's
      UP / DOWN set the climb through altitude hold in tilt mode and press W / S without it; the jet's W keeps a
      220 ms gap (a quicker double tap is AltSprint). Verification without a phone: the compile check, the JVM
      tests, and a differential replay that runs the old and the new FpsPad on stub Android classes through
      19 scripted default scenarios (menus, on foot, every vehicle seat, HUD screens, gamepad, focus loss) and
      requires identical traces (controls, keys, drawing, logs) with no layout file and pedals off, at six
      screen sizes and API 28; the only difference is the drawer's EDIT HUD pill. Asserting scenarios cover the
      levels, copies, added buttons, pedals and the editor (1159 checks, including every context and level drawn
      and seeded random touches that never press a key); the JVM tests run 3364 checks; planted mutations in the
      three classes were caught 110 times out of 120 (the rest are equivalent). An exception inside the editor
      is logged ("[touch] layout editor error") and closes it without saving, so it cannot end the game.
- [x] Mines on the second map (2026-12-26). Players reported: a claymore worked on the first map, and on the next
      map (disconnect, another singleplayer map, sniper kit) placing one ended the game. Reproduced on the PC
      build (Gulf of Oman, claymore, disconnect, Dalian Plant 16, claymore): SIGSEGV in QuadTree::drawPolygon
      from AIMineManager::mineAtRest, which draws a mine's danger polygons once it lies still (claymores and AT
      mines; bot games only). The call went through CommonSingletonServer::m_iDPStaticCreator to the first
      game's DPManager. Its IDPStaticCreator and IDPAIObjectCreator destructors (retail) compare
      AISingletonServer::m_iDPDynamicCreator, another base of DPManager at another address, so those two names
      were never unregistered when BF2AI::clear deleted it. ClassManager::registerSimpleSingleton never replaces
      a name, so the next game's AI read the dead object back. libaidll is reloaded at another address on Linux and
      Android, so its vtable pointed into the unmapped old library. The two destructors now unregister their
      name when the registry still holds them. The same PC run then placed the second map's claymore without a
      crash. No other AI interface destructor has this mismatch (a scan of AI/ for `if (X == this)` unregisters).
- [x] Frame time, heat and reports (2026-12-26; players asked for the OpenBF2142 port's changes; PC checks, not
      tried on a phone yet). The CPU side differs from OpenBF2142's (its time went to its own renderer's object
      sync): sampling the PC build's main thread (eu-stack, Gulf of Oman 16 with 15 bots, no frame limit) put
      a third of it in the effect runtime applying passes (bf2fx::Runtime::applyPass): every pass state and
      sampler was deep-copied (Value: type names, words, every sampler state) though nearly all are constants,
      and every shader binding and sampler was found by name (substrings and a scan of all parameters).
      setNumeric/getNumeric copied the parameter's Type and rebuilt its component list for each matrix set.
      Now constants are used in place (evaluate still runs for expressions and references), names and
      numeric layouts are cached per runtime (a mutex: effects are also built on worker threads), and the GLES
      sampler objects are found by their fields instead of a formatted string per sampler and draw. Same binary
      with the caches switched off and on, alternating runs: the main thread's CPU time per frame fell from
      11.5 to 7.1 ms and from 23.0 to 14.3 ms (the machine was busier in the second pair), about 38 %. DXT
      textures are unpacked on up to four threads (256x256 and larger), with RGB5_A1 packed in the same pass.
      Heat: the client's frame limiter (lockFps 100 by default; the swap interval is 0) spun on the clock for
      the rest of every short frame; it now sleeps until a millisecond before. The launcher's frame rate limit
      (30/45/60/90/120/off, default 60) sets lockFps through BF2_FPS_CAP, and the game asks Android for the
      screen mode that fits it (preferredDisplayModeId: 60 Hz for 30 and 60, 90 Hz for 45 and 90, the
      fastest when off). At 30 fps the PC client's main thread used about 46 % of a core. Very low: textures
      at an eighth (BF2_SKIP_MIP_LEVELS 3), the game's lowest rows, view distance 0.5 and 540 drawn lines
      (PC run with the map change above at mip skip 3 and 30 fps: no fault). The log gains `[android] device:`
      (SoC, ABI, cores, screen modes, the limit and the asked mode) and `[GLES] gpu:` (renderer, vendor,
      GL_VERSION with the driver's version); the launcher shows the last game's crash, or Android ending it
      for memory; .github/ISSUE_TEMPLATE has a bug and device report form.
- [x] Up to 254 bots (2026-12-26). The launcher's slider stopped at 63. The engine's server-side player limit
      does not stop bots here (GameServer::m_numPlayers is only ever decremented in this reconstruction), the
      AI sizes its tables from setMaxNBots and maps player ids 0-255 (m_botByPlayerId), and bot ids count down
      from 255 - players. 254 is the most with the local player: a 255th bot would get id -1 and index the AI's
      table at -1. PC check: Gulf of Oman 16 with 254 bots, 128 against 126, every bot up and moving for 70 s,
      fighting, no fault, about 60 fps on the PC. LAN players cannot join such a game (no free player id).
- [x] LAN phone-to-PC and PC-to-phone (2026-12-02): OpenBF2's PC client joined the phone's game, and the phone
      joined Gulf of Oman sp1/16 hosted by the PC client ([content] "same files as this host"; both players
      up). The first try was turned away with "level differs": the PC copy's server.zip carried an older
      tool's bot layers (map_sizes.py v8), the phone's was the pack's untouched file (MapSizes keeps a pack's
      own layers). Phone-to-phone worked too (tested on two phones, 2026-12-04).
