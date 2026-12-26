# Project Reality: BF2 1.9

[Project Reality](https://www.realitymod.com/) is a standalone mod: version 1.9 needs no Battlefield 2 installation. The
port plays its co-op layers (matches with bots, hosted by the phone) from the player's own copy of the installer. No file
of the mod is in this repository or in the APK.

## Playing

1. Copy the mod to the phone, into a folder of its own, in one of these forms:
   - already unpacked, which needs the least space and time: the folder the installer made on Windows (the one with `mods`,
     `python` and `pylib-2.7.12.zip`), or a copy of the app's own `mods/pr` folder. Maps you do not want can be left out
     (`mods/pr/levels/<map>`);
   - the installer: `setup.exe` and `setup-1.bin` to `setup-8.bin` in one folder (about 14 GB).
2. In the launcher tap **Add Project Reality: BF2 1.9** and choose that folder. It also works on the first screen, without
   Battlefield 2. For an unpacked folder the launcher asks:
   - **Move**: each file is deleted from your folder as soon as it is in the app, so the mod needs its space only once.
     Large files go in pieces of 32 MB, so a move needs about 150 MB free, whatever the size of the files. It cannot be
     undone; keep a copy on the PC. A move that is stopped goes on when the folder is chosen again.
   - **Copy**: your folder stays, and the same space is needed again.

   Leave up to 1 GB free for playing: the translated shaders are kept on the phone.
3. From the installer, choose maps. The mod itself unpacks to 6.7 GB; each map adds 6 to 300 MB, about 110 MB
   for most (all of them: 9.6 GB). More maps can be added later with the same button. Unpacking can be stopped with a tap
   and goes on where it was.
4. When it is done the installer can be deleted from the phone.
5. Choose **Project Reality: BF2** as the game and tap Play. The app's own start menu opens: **Create a server**, **Join a
   server on this Wi-Fi**, and the maps. A server has a name, a password if you want one, a list of maps played one after
   the other, the rounds on each map and a time limit. The app offers every map whose files are on the phone, with every
   mode and layer its files describe: Co-op with bots, Assault and Secure, Insurgency, Skirmish, Command and Control,
   Vehicle Warfare and Gun Game. Only co-op has bots.
6. On the spawn screen tap a kit, a spawn point on the map, then **SPAWN**.
   The touch buttons of this screen are in a row below the map. Every kit marked LIMITED needs a squad, and the leader's
   kit its squad leader: a rule of the mod's scripts, which hold the spawn back otherwise. In a server you host the port
   makes a squad of your own when you pick such a kit without one. In somebody else's server the screen stays open and
   says why; join or create a squad on the SQUAD tab, or take the rifleman (Warrior, third row), which needs none.
   Some LIMITED kits also need more members in the squad or are used up for the team.
   A "Press Page Up to Accept" line after spawning is an order of the commander to squad leaders; it goes away by itself.
7. To leave a match press Back (Escape) twice within five seconds.

The first start of a map takes long: the mod's shaders are translated once and then kept.

All graphics presets except High use the mod's own low shader set, which it ships for old graphics cards: it leaves out a
depth value written for every pixel, which is slow on phone GPUs.

Layers: 81 of the 85 maps have co-op layers, at 16, 32, 64 or 128 players, with the mod's names (Infantry, Alternative,
Standard, Large). The larger the layer, the more flags and vehicles, and the more memory: on the PC build a match takes 2.4
to 3.1 GB.

## Playing together on one Wi-Fi

Every server created on a phone can be joined by others on the same Wi-Fi or hotspot. On the other phone tap Play, then
**Join a server on this Wi-Fi**: servers are found by themselves once their map has loaded, with their name, map, mode and
players; or enter the address that the first phone shows on its Create a server page. A server with a password asks for it.
Both phones need the same version of the mod and the server's maps. The server ends for everybody when the phone that
created it leaves.

## What does not work

- **The mod's own main menu and its servers.** The menu starts only for the mod's Windows launcher, which it checks with an
  encrypted exchange. The port does not imitate that launcher. It starts matches directly from the command line instead
  (`+hostServer 1 +loadLevel <map> +gameMode gpm_coop +maxPlayers <size>`), and quitting a match returns to the Android
  launcher. The app has a start menu of its own instead.
- **Online play.** The mod's servers use its own accounts (a Steam sign-in through its launcher), and its
  [licence](https://www.realitymod.org/licensing) wants unmodified files on public servers and a separate server licence for
  hosting internet servers. The engine therefore joins addresses of the local network only. Online play would need the
  Project Reality team's agreement.
- The mod's menu inside a match, for the same reason: opening it ends the game. Back pressed twice leaves the match instead.
- The mod's voice program (Mumble) is a Windows program.
- Not in the engine yet: the aiming computer of tanks (`Fcs`), the fog of the thermal sights, a few weapon properties
  (`isCoax`, `hasIronFcs`, `proneOnlyReload`), and changing a projectile's life time from the scripts.
- The mod's scripts refuse servers for 100 players or more, so the 128-player layers run with 64 player slots; the bot
  count comes from the launcher.
- Some bots get the default kit of their army instead of the map's variant: the mod's script that reads the variants stops
  with an error (`realitybots`, seen with its files as shipped).

The mod covers the picture with "Failed linking to the Launcher" while its launcher is absent. The port leaves that cover out
in matches it hosts itself and in matches joined on the local network, and only there. The mod's remote administration port and a web request its scripts make at the
start are switched off, as a match on one phone needs neither.

## How it is built

The engine is built twice (`tools/build_apk.sh`, or `tools/build_linux_pr.sh` for a PC): `libbf2_client.so` for Battlefield 2
and its mods, and `libbf2_client_pr.so` for Project Reality (`-DBF2_PROJECT_REALITY_DIR=<repo>/project-reality`). The app
loads one of them. What only the mod needs is behind `BF2_PROJECT_REALITY`. A few faults found with the mod are fixed in
both: bots are split evenly between the teams when the bot count comes from the bot settings, the scripts get the weapon
itself in the weapon change event, text with accents or color codes is no longer dropped, and closing a large mod is quick.

- `project-reality/python27/`: CPython 2.7.18 as `libdice_py27.so`. The mod's scripts are compiled for Python 2.7, the
  game's own Python is 2.3. The sources come from python.org (`tools/fetch_deps.sh`).
- `project-reality/ProjectReality.cpp`: what the mod's own Windows build of the game adds and its scripts call: object
  properties, HUD values, timers.
- `project-reality/modules/`: stand-ins for Python modules. The mod reads and patches the memory of the original program
  (`realitymemory`); the stand-in answers the same calls through the engine. The mod's scripts are used as they are.
- `patches/mojoshader-texld-modifiers.patch`: source modifiers on `texld` in ps_1_4, used by the mod's shaders.
- Engine changes: `if` / `else`, variables and `-> variable` in console scripts, larger HUD tables, map size 128.
- `InnoInstaller.java`, `Lzma.java`, `PrImport.java`: read the Inno Setup installer directly, so nothing of it is run. Every
  file is checked against the installer's SHA-1. Windows programs are left out. The mod's files for the game's own
  folder (`python`, `admin`, `pylib-2.7.12.zip`) go to `mods/pr/openbf2/`, because Battlefield 2 has other files
  of the same name.
- `PrFolder.java`, `SourceFolder.java`: take the mod from an unpacked folder by moving or copying. A file is deleted from the
  folder only when its copy is on the storage with the right size; a large one is moved from its end, each piece cut off the
  original once it is on the storage. Battlefield 2's own import (`GameFolder.java`) works the same way. The list the unpacking leaves (`installed.txt`) shows
  whether a USB copy missed files.
- `PrMatch.java`: the server: the maps in the game folder with their modes and layers, the command line, and the two scripts
  with the server's settings and maps that the engine reads (`BF2_PR_SERVER`, `BF2_PR_MAPS`). `LanGames.java` finds servers.

Profiles are kept apart from Battlefield 2's (`state-pr`), as on a PC: the default keys and settings differ.

## Tested

On a phone (Galaxy A25) the mod starts, loads a map and spawns the player as the rifleman; the other kits waited for a
squad, which the port now makes, and that has not been tried on a phone yet. The rest is tested on the PC build (OpenGL ES, the same
renderer as the phone's). With 24 bots, the player and the bots spawned on: Gaza 16, Muttrah City 64, Kashan Desert 128,
Omaha Beach 32, The Falklands 16, Operation Barracuda 32 and Korengal 64. Spawning by tapping the spawn screen, a match of
200 seconds with fighting bots, ending the round and loading the map again, the low shader set and leaving with Back twice
were tested on Gaza 16. All seven kits of both teams spawned there without a squad made by hand, as did a second life with
another kit and a kit chosen right after switching team.

Servers, also on the PC build, on Gaza: the app's page offers all 85 maps of the mod with the 744 modes and layers of their
files. A server with a name, a password and a list of maps was started; its round ended at the time limit and the next
map, in another mode, came by itself. Co-op, Assault and Secure, Insurgency and Skirmish were started. With two copies on
one PC the app's search showed the server's name, map, mode, players and password; a player without the password was turned
away and one with it got in; players who joined a running round chose a spawn point and played. An address outside the
local network is refused. Command and Control, Vehicle Warfare and Gun Game have not been tried.

The installer reader was tested on a PC with the real installer: 330 files taken at random, and a
whole import stopped half way and continued. Moving and copying an unpacked folder was tested on a PC too (killed at
every step and continued, on a storage with 180 MB free, a file read short, a delete refused, files missing); a Windows installation only as an imitation of its layout.
