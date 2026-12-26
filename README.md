# OpenBF2 for Android

An Android port of [OpenBF2](https://github.com/kr4uzi/OpenBF2) (the open-source Battlefield 2 engine),
aimed at phones whose GPUs have only Vulkan 1.1 and no BC texture compression, such as the Galaxy A25
(Mali-G68). The port renders through OpenGL ES 3. It also plays the standalone mod Project Reality: BF2 1.9.

## Download

**[Download OpenBF2.apk](https://github.com/sami16kazah/open-bf2-android/releases/latest/download/OpenBF2.apk)**
(about 29 MB; [all releases and their notes](https://github.com/sami16kazah/open-bf2-android/releases))

The app holds **no game files**: you need your own Battlefield 2 (version 1.50) or Project Reality: BF2 1.9.
It runs on Android 9 or newer with a 64-bit (arm64) processor.

1. Copy your game folder from a PC to the phone.
2. Open the APK on the phone, allow installing from that source, and start OpenBF2.
3. Choose the game folder. **Move** needs the game's space only once, **Copy** needs it twice.
4. Pick the graphics (Very low for older phones), the frame rate limit and the number of bots, and tap Play.

More: [Installing](#installing), [Project Reality](#project-reality), [Performance and heat](#performance-and-heat),
[Reporting a bug](#reporting-a-bug).

## Status

The app runs on a Galaxy A25 (Mali-G68): menus, singleplayer and co-op with bots at 16, 32 and 64 players on
the Battlefield 2 and Special Forces maps, and touch, gamepad, mouse and keyboard controls. Big maps play
without crashing, including the whole-map 64-player layers of community packs. Tested on phones:

- LAN between two phones, and between a phone and a PC both ways (see [LAN games](#lan-games)).
- Internet play through OpenSpy: logging in, the server list, and joining public servers once the
  original map files are added (see [Online play](#online-play-openspy-bf2hub)).
- Other mods added with the launcher's Add mods (Desert Conflict Xtended, Alpha Project).

New in [v2026.12.26](https://github.com/sami16kazah/open-bf2-android/releases/tag/v2026.12.26). This build is tested
on the PC version of the port; reports from phones are welcome:

- **Project Reality: BF2 1.9**, first version, without needing Battlefield 2. Create a server from the maps on the
  phone (co-op has bots) or join one on the same Wi-Fi. Every kit can spawn: for the ones that need a squad, a server
  you host makes the squad for you. An earlier build started, loaded a map and spawned on a Galaxy A25 (see
  [Project Reality](#project-reality)).
- Smoother: much less processor work for every frame, and no more freeze when you spawn, die or respawn (see
  [Performance and heat](#performance-and-heat)).
- The Battlefield 2 files can be moved into the app, so they need their space only once.
- A frame rate limit (30 / 45 / 60 / 90 / 120 fps or off; 60 by default), which keeps the phone cooler.
- A Very low graphics preset for older phones or phones that get hot, and textures that load on up to four CPU cores.
- Up to 254 bots (the original game stops at 64 players).
- Placing a claymore or AT mine on the second map after a disconnect no longer closes the game.
- The log names the phone's chip, screen, GPU and driver and says every 10 seconds where the time of a frame goes;
  the launcher shows the last game's crash (see [Reporting a bug](#reporting-a-bug)).

Progress and the reasons behind each fix are in [docs/gles-backend.md](docs/gles-backend.md).

Known problems:

- Servers that require PunkBuster cannot be joined: PunkBuster's client is a Windows program with no
  Android version. The server list's Punkbuster column and filter show which servers need it.
- BF2Hub: its services answer, but logging in and joining are not tried yet, and it may not accept new
  accounts.
- Hosting an internet game from the phone ("Create Local makes internet games") is not tried yet; it needs
  the router to forward the game's ports to the phone.
- Players need the same game files and app version for LAN games (see [LAN games](#lan-games)); a phone
  that went through older app versions can differ from a fresh install in its map archives, and is then
  turned away as "modified content".
- Helicopter tilt mode and altitude hold may still need tuning.
- Bots in boats, on maps whose navigation data has no boat route type (Gulf of Oman, Sharqi Peninsula,
  Zatar Wetlands, and Devils Perch, Ghost Town and Mass Destruction in Special Forces), plan with the
  tank routes, so they may not find a way across water.
- Voice chat's recording (TALK, LEADERS) is new and not tried in a game yet.
- Jets' second seat (the weapons officer of the F-15E, Su-34 and Su-30MKK): it now always has FIRE and
  CAMERA (the right button, which turns the laser camera on); the log names the controls each seat got
  (`[touch]`). A lighting or texture fault inside the jet cockpit is reported and not looked at yet.
- Project Reality: only servers the phone hosts and servers on the same Wi-Fi; no online play, voice chat or main menu
  of its own (see [docs/project-reality.md](docs/project-reality.md)).
- Very low graphics: some ground in deep shade is almost black (seen in Project Reality's Operation Barracuda).
- Some phones get hot (reported on a Poco F6, above 40 °C). The frame rate limit and Very low help; see
  [Performance and heat](#performance-and-heat). More than 64 bots has run on the PC build only.

## Installing

1. [Download the APK](#download) on the phone, open it and allow installing from that source. Or build it yourself
   (see [Building the APK](#building-the-apk)) and run `adb install -r out/android/OpenBF2.apk`.
2. Start OpenBF2. The launcher asks for your own Battlefield 2 1.50 installation:
   - copy its folder (the one holding `mods` and `python`) to the phone and choose it. About 4 GB go into the
     app; the Windows `.exe`/`.dll` files are skipped. **Move** deletes each file from your folder once it is
     in the app, so the game needs its space only once (and about 150 MB free); **Copy** keeps your folder;
   - or, from a PC over USB, copy `mods`, `python`, `Settings` and `pylib-2.3.4.zip` to
     `Android/data/io.github.sami16kazah.openbf2/files/game`.
3. After the import the launcher makes the bot layers for every map and shows its progress.

To update, install the newer APK over the older one. **Do not uninstall first: that deletes the game files in the
app.** An APK from the releases page does not install over one you built yourself (and the other way round), because
they are signed with different keys; a build keeps its key in `out/android/dotandroid`.

## Project Reality

[Project Reality: BF2](https://www.realitymod.com/) 1.9 is a standalone mod, so it can be played without
Battlefield 2 or next to it. Copy its installed folder from a PC (with `mods`, `python` and `pylib-2.7.12.zip`) or
its installer (`setup.exe` with `setup-1.bin` to `setup-8.bin`, about 14 GB) to the phone, tap **Add Project
Reality: BF2 1.9** in the launcher and choose that folder. An installed folder can be moved into the app, so it
needs its space only once. The mod takes 6.7 GB and all maps together 9.6 GB more. Then choose Project Reality as
the game, tap Play, and create a server (its maps, modes and layers come from the files on the phone; co-op has bots)
or join one on the same Wi-Fi.

On the spawn screen, kits marked LIMITED need a squad, a rule of the mod. In a server you host the app makes a squad
for you when you pick one; in somebody else's, join or create one on the SQUAD tab first. For smooth play on a phone
use Very low graphics and 15 to 30 bots.

The mod's own main menu, its online servers and its voice chat work only with its Windows launcher and are not
available. It needs a faster phone and more memory than Battlefield 2, and the first start of each map takes long.
Press Back twice to leave a match. Details: [docs/project-reality.md](docs/project-reality.md).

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
- Add mods (launcher): adds any mod to the game folder's mods/, then lists it in the launcher's mod
  choice. Pick either a folder (a mod's own folder, a folder holding several mods, or an installer
  unpacked on a PC) or a file: a mod's .zip, or a self-extracting .exe that is a zip inside (WinZip and
  7-Zip zip installers, such as Desert Conflict Xtended's dconxfull_0.22b.exe). A mod is a folder with a
  mod.desc. Folders a mod loads files from (the `mods/<name>/` lines in its ClientArchives.con and
  ServerArchives.con, e.g. Desert Conflict's dcon for dconx) are added with it when the picked folder or
  file has them; the launcher names any that are missing. A mod replaces an older copy only once its new
  copy is complete; Battlefield 2 and Special Forces are never replaced, and Windows programs (.exe, .dll)
  are left out. A .zip or .exe that is cut short (an interrupted copy) is refused and nothing is added:
  copy it to the phone again. An installer that has to run on Windows (most NSIS or Inno Setup installers) cannot be
  read on the phone: install it on a PC, or unpack it there without running it (Inno Setup:
  `innoextract setup.exe`, e.g. Alpha Project 0.2), and add the mod's folder or a .zip of it. A .zip or .exe
  needs free space for the unpacked mod (about 1.2 GB for Desert Conflict Xtended). Mods can also be copied
  from a PC over USB into Android/data/io.github.sami16kazah.openbf2/files/game/mods; check the copy is
  complete before using it (a cut-short copy loses the files copied last).
- Mod repairs when Play is tapped: a mod without its own bot scripts gets Battlefield 2's (see below), and a
  Python folder inside one of the mod's Python packages that lacks its __init__.py gets an empty one (Alpha
  Project 0.2 ships game/gamemodes without it, so none of its game modes loaded and every map stopped with
  "failed to initialize gamemode").
- Bots in mods: a map gets bot games (singleplayer, co-op) when it has its AI setup (AI/AI.ai) and bot
  navigation data (AIPathFinding); the launcher adds the layers, as for Battlefield 2's maps. A mod made
  without bots (no AI folder of its own, such as Desert Conflict Xtended) gets Battlefield 2's bot scripts
  when you tap Play. In Desert Conflict Xtended 12 of the 38 maps have navigation data (Daqing Oilfields,
  Dragon Valley, FuShe Pass, Mashtuur City, Road to Jalalabad...); the others are played by hosting a game
  (Multiplayer, Create Local) for LAN players. On the PC build all 16 of its bot layers run with 15-17
  bots; some bots stand still where its bot areas lie outside the navigation data. Alpha Project 0.2
  (unpacked from its Inno Setup installer on a PC) ships its own bot scripts and bot layers for all 13 maps;
  on the PC build all 28 run with bots.
- Launcher options: the game or mod to play (Battlefield 2, Special Forces and every other mod in the
  game folder's mods/ that has a Mod.desc, such as a 64-player singleplayer pack; mods other than these
  may use content the port does not run yet, and bots need their maps' AI navigation), number of bots (up
  to 254, past the original game's 64 players; 254 ran on the PC build on Gulf of Oman, 128 against 126; each
  bot costs CPU, and a game with that many bots has no free player slot for LAN players), bot skill, all weapons unlocked,
  CD keys (see [LAN games](#lan-games)), intro videos (off by default; the ESC button skips videos and
  closes menus), graphics Very low / Low / Medium / High. The phone's GPU has no DXT (S3TC) support, so
  textures are unpacked when loaded (on up to four CPU cores): Medium (the default) loads them at half size,
  a quarter of the memory, which big maps need on a phone. Very low, for older phones or ones that get hot,
  loads them at an eighth, uses the game's lowest settings and a shorter view, and draws 540 lines instead of
  720.
- Frame rate limit (launcher): 30, 45, 60 (the default), 90, 120 fps or off. A lower limit is steadier, cooler
  and saves battery. The game also asks Android for the screen rate that fits the limit (60 Hz for 30 and 60,
  90 Hz for 45 and 90 where the screen has it, the fastest when off), so 90 and 120 need a screen that fast.
  Waiting for the next frame no longer keeps a CPU core busy.
- Weapon spread (launcher): the spread of your own weapons, 25-100 % of the game's (100 = unchanged), in
  games the phone hosts; bots keep theirs, and other servers are not affected. LMGs and sniper rifles
  spread most while a move key is held (the RUN lock too), so stand, crouch or lie down to shoot them.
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
  - jets: the stick is throttle (push all the way for afterburner) and rudder sideways; the right side is
    a flight stick; FIRE, missiles/bombs, FLARES, LOOK (hold and slide), EJECT
    (hold);
  - helicopters, tilt mode (on by default): the right (blue) stick sets how far the helicopter leans (push
    up to fly forward, sideways to bank) and a released stick levels it so it hovers; the left stick's
    up/down sets the climb rate and centred holds the height; sideways turns it, harder the further you
    push. Past 60 degrees of lean the right stick turns it directly until it is nearly level. With tilt
    mode off the right stick turns the helicopter like a mouse and the left stick presses the collective;
  - locks: lift the left thumb in the ring above the stick to keep running (RUN), driving (CRUISE) or
    full throttle (THR); tap the tag to unlock (not with pedals);
  - pedals (launcher checkboxes for tanks, cars and boats, for jets and for helicopters; EDIT HUD can turn them
    on or off per vehicle kind and seat): hold GAS to drive and BRAKE to brake, then reverse (both together
    brake), and the stick only steers, with no CRUISE lock; sliding the finger on GAS aims the turret, as on
    FIRE. Jets get THR+ (throttle), AB (afterburner) and THR- (slow down); the stick is the rudder, with no
    THR lock, and sliding on THR+ flies. Helicopters get UP and DOWN: in tilt mode they set the climb and the
    height holds when you let go; without tilt mode they press the collective;
  - AIM and RELOAD check the weapon's answer and press again when a press was lost; an empty magazine
    reloads by itself; a bolt-action rifle zooms back in after its shot;
  - leaders get ORDERS (squad rose) and CMDR; questions (squad invites, commander requests) show YES/NO;
  - voice chat (launcher setting, asks for the microphone): hold TALK to speak to your squad (B), squad
    leaders and the commander hold LEADERS (V) to speak to the commander and the other leaders; the
    commander screen has TALK on the left;
  - MORE: menu, map, score, chat, keyboard, squads, weapon slots or seats, horn, drop kit, console, EDIT HUD;
  - EDIT HUD (MORE > EDIT HUD): move a control by dragging it, resize it (- / +), hide it, COPY it (a copy
    does exactly what its control does and shows whenever it shows, for example FIRE on both sides), or
    + ADD any MORE key as an on-screen button (MAP, HORN, chat ...; it shows where MORE offers it). Changes
    go to a level: ALL > the situation or vehicle (on foot, skydiving, parachute, ladder, dead, tank, APC,
    anti-air, jeep / car, boat, jet, helicopter, emplacement) > the role or seat (soldier, squad leader or
    commander on foot; driver or pilot, gunner, passenger in vehicles) > the seat number, and the in-game
    screens (spawn / squad, commander screen) and the menus have levels of their own. Each level keeps only
    what it changes and the most specific level wins, so a commander, a tank gunner or a jet pilot can each
    have a different HUD. The editor previews any situation (a typical seat of that kind: the game tells the
    controls a vehicle's kind and seat number, not its model, so all vehicles of one kind share their levels).
    The game keeps running and nothing stays pressed while it is open; UNDO steps back; DONE saves (to
    files/touch-layout.txt); CANCEL or Back discards, asking first if something changed. Edits not saved
    with DONE are lost if the game quits (and if the editor ever hits an error it closes without saving). The
    launcher's Reset EDIT HUD puts every control back;
  - the spawn screen, the commander screen and the other in-game screens: a tap clicks where you lift the
    finger; slide to aim, and the pointer sits above the finger so you see it and the item under it, then
    lift to click; hold still for half a second to right-click, then slide to an item and lift to pick it.
    R-CLICK makes the next tap a right click (it reads TAP MAP until then); a right click goes straight to the
    screen, not through the mouse button. Orders: the squad leader gives them on the spawn screen's map
    (MORE > SQUADS, or the screen after a death; not the big map, as in BF2), the commander on the commander
    screen: a right click on the map opens the menu (zoom, artillery, UAV, supplies, vehicle drop, move,
    defend, attack, repair, destroy, mine). In BF2 only the spawn screen's SQUAD tab takes them; the port's
    right click on the KIT tab's map goes to the SQUAD tab with the menu open. ZOOM (the N key) zooms these maps in two steps and back out, and the arrow pad
    beside them moves a zoomed map (an addition: BF2 itself only zooms on the clicked point). On the commander
    screen the arrows move the commander camera, as a tap on the map does; at the closest zoom (the live
    camera picture) the picture follows about a second later;
  - menus: touch is the mouse; KEYS opens the keyboard. Tap a text field first (IP address, account name, e-mail,
    password), then KEYS, then type: the keyboard has no suggestions, so every key reaches the game at once.
    For a field under the keyboard, close it (Back), tap the field and press KEYS again.
  - quick FIRE taps each fire a shot (semi-automatic and bolt-action weapons).
  The launcher sets look speed (and while zoomed), the AIM button (toggle, hold, toggle + peek), turret
  and flight stick speed, vehicle aiming (stick or drag), the WPN tap, the exit hold, the shortest key
  press, button size and visibility, the crouch toggle, re-zoom, auto-reload, the forward lock, the left
  FIRE, hints, the flight stick direction, vibration, helicopter tilt mode and the lean at full stick,
  pedals for land vehicles and boats, jets and helicopters, and a reset of the EDIT HUD changes.
- Gamepad, mouse and keyboard: a mouse and a keyboard work as on a PC (mouse look in game, clicks in menus).
  A gamepad is turned into BF2's keys and mouse by situation: left stick move (click: sprint toggle), right
  stick look or aim (vehicles turn the turret, jets and helicopters fly; tilt mode works with it), RT fire,
  LT aim, A jump, B crouch, X reload, Y enter/exit, LB radio (hold, aim at a message, RT sends it), RB next
  weapon, right stick click camera, d-pad prone / pick up kit / squad orders / map, Start menu, Select
  scoreboard; in menus and on the spawn and commander screens the sticks move the pointer, A or RT
  clicks, B goes back and X is Enter. The launcher's Touch controls setting: Shown, Auto (hidden while a
  gamepad, mouse or keyboard is used, until a finger touches the screen; the default) or Hidden.
- LAN games: see [LAN games](#lan-games).
- Log for bug reports: Android/data/io.github.sami16kazah.openbf2/files/openbf2.log (the run before it
  is openbf2.prev.log, which is the one to send after a crash). A run that crashed or that Android ended
  (anything but quitting or closing it) also keeps its log as `openbf2.crash-<date>-<time>.log`, the newest
  three, so a crash's log survives later starts; the next log's first lines say how it ended (for "killed by
  a signal", 9 is Android ending it, usually for memory, 6 or 11 a crash). The launcher shows the build's
  date and commit. Besides the engine's own lines the log has:
  - `[level]`: the layer each level plays;
  - `[AI]`: the bots' strategic areas, and the route types a map lacks;
  - `[bots]`: spawns, refused spawns with the reason, deaths with who hit them and with what, revives,
    and every 20 s a summary per team (bots up, down and dead, moving or not, tickets, spawn groups
    open to bots);
  - `[lan]` and `[join]`: the LAN search (who answered, what was listed) and each step of a join, with
    the server's refusal code when it ends;
  - `[content]`: on the host, whether a joining player's files matched (misc files, archives, level);
  - `[heli]`: once a second while flying a helicopter in tilt mode, its lean, the wanted lean, the turn
    rate, the input sent and the climb rate;
  - `[touch]`: for each vehicle seat, the controls it got (seat, control map, weapons, HUD mode);
  - `[crash]`: the signal and the backtrace of a crash;
  - `[android] device:` and `[GLES] gpu:`: the phone's SoC, CPU and screen modes, the frame rate limit, the
    GPU and its driver version;
  - `[GLES] [perf]`: every 10 seconds, the frame rate and where a frame's time goes (see
    [Performance and heat](#performance-and-heat)).

  The launcher shows the last game's crash, or Android ending it for memory, with the log's path. Bug and
  device reports: see [Reporting a bug](#reporting-a-bug).

## Performance and heat

- Frame rate limit (launcher): 60 fps by default. 30 or 45 keep a phone cooler and its battery longer; 90 and
  120 need a screen that fast and run hotter; Off draws as many frames as the phone can, the hottest choice.
  The game asks Android for the screen rate that fits the limit; some phones keep games at 60 Hz anyway (the
  log's `[android] device:` line shows the rate asked for and the screen's modes).
- Graphics: Very low is the lightest (textures at an eighth, the game's lowest settings, a shorter view, 540
  drawn lines); Medium is the default; High needs a lot of memory on big maps.
- Bots: each bot costs CPU time (their decisions and route finding). 15-30 bots suit most phones; up to 254
  are possible.
- Processor work per frame, measured on the PC build: 38 % less in one round of changes, then 10.4 to 6.7 ms in a
  Project Reality match with 48 bots at the highest settings. Waiting for the next frame no longer keeps a CPU
  core busy.
- The log's `[GLES] [perf]` line, every 10 seconds: frames a second, the longest frame, the processor time of a frame
  (`cpu`) and what was drawn. `cpu` near the frame time means the processor is the limit (fewer bots help); well below
  it, the graphics chip is (Very low helps).

## Reporting a bug

Open an issue with the [Bug or device report](https://github.com/sami16kazah/open-bf2-android/issues/new?template=device-report.yml)
form and attach the log: `Android/data/io.github.sami16kazah.openbf2/files/openbf2.log` (after a crash also
`openbf2.prev.log`, or the `openbf2.crash-<date>-<time>.log` the game kept). Copy it with a file manager or
over USB. The form asks for the phone, the build shown in the launcher, the graphics setting, the frame rate
limit, the map and the log's `[android] device:` and `[GLES] gpu:` lines. Test reports from phones that work
are welcome too.

## LAN games

- Host: Multiplayer > Create Local (Co-op for bots), or a singleplayer game. Both show in the LAN lists
  of players on the same Wi-Fi (the game answers on UDP query port 29900, the game port is 16567).
- Tested: phone to phone (2026-12-04), PC to phone and phone to PC (2026-12-02).
- Join: Multiplayer > Join Local > Update Server List, pick the game and Join Server, or Connect to IP.
- CD key: joining sends one (BF2 answers the host's challenge with it; without one the client left every
  server right after connecting). The app makes a random key for each install, which LAN games accept,
  and different phones get different keys. Servers that check keys need your own: enter it in the
  launcher's CD keys fields (Battlefield 2 and Special Forces, 20 letters and digits); an empty field goes
  back to the random key. Keys stay in the app's private files.
- Files: a game the phone hosts checks each joining player's files and accepts those that match DICE's
  fingerprints or the host's own. The app adds bot layers to every map, so players need the same game
  files (the same map packs) and the same app version. Different files are turned away with "modified
  content"; the host's log has a `[content]` line saying which part differed.

## Online play (OpenSpy, BF2Hub)

GameSpy, which ran BF2's internet play, is gone; community services run the same protocol for free. The
launcher's "Online play" chooses one: OpenSpy (the default), BF2Hub, your own PRMasterServer (below), or Off
(LAN only). The engine then looks every GameSpy name up under the service's own domain (gpcm.gamespy.com as gpcm.openspy.net, and so on; the
engine's provider file, +onlineProviderConfig). LAN games work with every choice.

- Account: Multiplayer asks for an account of the chosen service. Create one in the game's login box (or on
  the service's website) and use a password you use nowhere else.
- Servers: Multiplayer > Join Internet lists the service's servers. OpenSpy lists BF2 servers in the game
  (its website's statistics showed none on 2026-12-03). BF2Hub's game services answer under bf2hub.p.bf2.org,
  not under bf2hub.com, which is what the app uses.
- Your own PRMasterServer: [PRMasterServer](https://github.com/realitymod/PRMasterServer) is a free program, not a public
  service, that somebody runs on a PC or server for their friends: logins, accounts, the server list and CD keys. There is
  a [container image](https://hub.docker.com/r/startersclan/prmasterserver) of it; its `modwhitelist.txt` must list `bf2`
  (it allows only Project Reality otherwise). Choose it in the launcher and type its address. It is for Battlefield 2
  and its mods here, not for the Project Reality mod (why: [docs/project-reality.md](docs/project-reality.md)). Not
  tried with a running one yet.
- Original map files: public servers that check content compare the player's map archives (client.zip and
  server.zip) with DICE's fingerprints, and the bot layers the launcher adds (and community map packs) change
  server.zip: such a server refuses the phone ("modified content"), and one that does not check crashes it
  when its objects do not match the phone's map ("Networkable already added to network manager"). On a PC,
  `tools/retail_levels.py --install "<BF2 folder>"` takes the original server.zip of every map from the free
  BF2 1.50 dedicated server (a container image; nothing is run), checks each against the map's fingerprints
  with that install's client.zip, and makes out/retail-levels/OpenBF2-online-maps.zip (about 220 MB). Copy it
  to the phone and use the launcher's "Add online map files": each map gets it as server_retail.zip, used
  only when joining another game's server with the same layer; games the phone hosts keep the bot layers.
  On the PC build, `tools/retail_levels.py --skip-extract --into out/content` puts the same files into the PC's
  game folder (server_retail.zip per map).
- Hosting on the internet: BF2's menu has only Create Local, which takes the profile's internet setting
  (GameServerSettings.setInternet); the launcher's "Create Local makes internet games" sets it. Such a game
  announces itself to the chosen service and is listed under Join Internet, if the service can reach the
  phone: on Wi-Fi with the router forwarding the game port (UDP 16567) and the query port (UDP 29900) to the
  phone; mobile data (carrier NAT) cannot host. It plays the original map files when they give the same layer
  (players with a normal BF2 join it), so bots only where the original maps have them. If the service cannot
  be reached the game stops with "Your server cannot communicate with the required internet backends".
- Tested on the phone: it logged in to OpenSpy (an account made in the game's Create Account), listed its
  servers and joined them. Without the original map files one server refused the modified map and another
  crashed on it (2026-12-03); with them, joining works (2026-12-04). On the PC a client with the original
  file joined a host running the original Strike at Karkand and was accepted by DICE's fingerprints.
- CD key: OpenSpy's servers accepted the random key the app makes; the launcher's CD keys fields take your
  own if a server wants it.
- PunkBuster: servers that require it refuse the phone ("This server requires players to enable
  PunkBuster"); its client exists only for Windows. Use the server list's Punkbuster filter.
- When the game restarts itself (a mod switch, joining a server that runs another mod, a new video profile),
  the launcher starts it again with the engine's new command line (the game runs in its own process; the
  launcher stays behind it and is back when the game quits).

## Game data

This repository and its releases contain no game files. You need your own Battlefield 2 installation (version 1.50) or
your own copy of Project Reality: BF2 1.9. The port reads the game data from your device.

## What is here

- `engine/`: OpenBF2 as a git submodule, kept unmodified. The port's engine changes are a patch.
- `patches/0001-gles-native-device.patch`: the engine changes. They build OpenBF2's native Direct3D 9
  device (from the macOS client) on Linux and Android with an OpenGL ES 3 backend, and add the port's
  fixes (bots that move and do not crash on 32/64-player maps, all weapons unlocked, mines after a map
  change), its speed-ups (the shader effect runtime, uploads, the frame rate limit) and its log lines.
- `gles/`: the OpenGL ES 3 bridge (`GlesBridge.cpp`) and the GLSL shader fix-ups (`GlslPatch.inc`).
- `project-reality/`: what the engine needs for Project Reality (Python 2.7 and the functions its scripts call).
- `android/`: the app. The launcher (`SetupActivity.java`) imports the game data, adds maps and mods, and
  holds the bot, graphics, touch and online settings. `MapSizes.java` makes the bot layers for every map
  size, `Graphics.java` holds the graphics presets and the frame rate limit, `GameFolder.java` adds
  Battlefield 2, `SourceFolder.java` moves or copies a picked folder, `ModImport.java` adds mods,
  `Online.java` and `OnlineMaps.java` set up internet play, `PrImport.java`, `PrFolder.java` and
  `PrMatch.java` add Project Reality and start its matches, `LanGames.java` finds its matches on the
  Wi-Fi, and `FpsPad.java` is the touch and gamepad controls. `jni/` holds the native glue and `compat/` small build shims.
- `.github/ISSUE_TEMPLATE/device-report.yml`: the bug and device report form.
- `tools/`:
  - `build_apk.sh`: the APK.
  - `build_android_deps.sh`: the third-party libraries for Android.
  - `android/Containerfile`: the build image (Android SDK and NDK r27).
  - `fetch_deps.sh`: downloads the pinned third-party sources and checks their SHA-256.
  - `build_linux_gles.sh` and `build_linux_baseline.sh`: PC builds for testing (OpenGL ES, and the
    DXVK reference); `build_linux_pr.sh` is the one for Project Reality.
  - `map_sizes.py` and `bot_settings.py`: the app's bot layers and bot settings for a PC copy of the
    game.
  - `retail_levels.py`: the original map files for internet servers (see
    [Online play](#online-play-openspy-bf2hub)).
- `docs/gles-backend.md`: design, status, and the reasons behind each fix.
- `docs/project-reality.md`: Project Reality: how to add and play it, what is missing, how it is built.

The iPhone port of the same engine and app is a separate repository:
[open-bf2-ios](https://github.com/sami16kazah/open-bf2-ios).

## Building the APK

```bash
git submodule update --init
git -C engine apply ../patches/0001-gles-native-device.patch
tools/build_apk.sh            # out/android/OpenBF2.apk
```

The build runs in podman (or docker) and makes the engine twice: for Battlefield 2 and its mods, and for Project
Reality. The first run downloads the pinned sources (`tools/fetch_deps.sh`), builds the `bf2-android-build` image, which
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
tools/build_linux_gles.sh     # Battlefield 2 and its mods
tools/build_linux_pr.sh       # Project Reality
```

The PC build scripts use podman and the engine's own `tools/linux/Containerfile`.

## Licences

[OpenBF2](https://github.com/kr4uzi/OpenBF2) is licensed under the GPL-3.0 (`engine/LICENSE`). The app also contains SDL 3,
OpenAL Soft and Python under their own licences. Battlefield 2 is a trademark of Electronic Arts, and Project
Reality belongs to its team; this project is not connected with either.

---

Contribution by sami16kazah
