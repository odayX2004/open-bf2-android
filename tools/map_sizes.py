#!/usr/bin/env python3
"""Bots on every map size, for a copied Battlefield 2 installation (the PC twin of the app's MapSizes.java).

BF2 ships bot layers (co-op, singleplayer sp1) only at 16 players and conquest at 16/32/64. For each
level under <game>/mods/*/Levels, every conquest size with AI strategic areas is copied to
  - co-op (gpm_coop/<size>): multiplayer/LAN games with bots, and
  - singleplayer: sp2 (32 players) and sp3 (64) - the engine picks sp1/sp2/sp3 by player count,
in the level's server.zip, and Info/<level>.desc lists them with ai="1". Idempotent. Run it on a copy,
never on the original install:

    tools/map_sizes.py out/content
"""
import re
import shutil
import sys
import zipfile
from pathlib import Path

MARK = ".mapsizes-v6"
SP = {"32": "sp2", "64": "sp3"}          # sp1 (16) ships with the game
MAPTYPE = re.compile(r"<maptype([^>]*)>(.*?)</maptype>", re.S)


def strategic_areas(objects):
    """AI strategic areas for a layout that ships none (conquest 32/64): one per control point, on the
    point's layer, linked to its neighbours (a spanning tree plus each point's two nearest)."""
    text = objects.decode("latin-1").replace("\r", "")
    templates = {m.lower() for m in re.findall(r"ObjectTemplate\.create\s+ControlPoint\s+(\S+)", text)}
    points = []
    for m in re.finditer(r"Object\.create\s+(\S+)\s*\n(.*?)(?=\n\s*\n|\n\s*rem|\Z)", text, re.S):
        if m.group(1).lower() not in templates:
            continue
        pos = re.search(r"Object\.absolutePosition\s+(\S+)/(\S+)/(\S+)", m.group(2))
        layer = re.search(r"Object\.layer\s+(\d+)", m.group(2))
        if pos:
            points.append((m.group(1), tuple(float(v) for v in pos.groups()), layer.group(1) if layer else "1"))
    if len(points) < 2:
        return None
    def dist(a, b):
        return ((a[1][0] - b[1][0]) ** 2 + (a[1][2] - b[1][2]) ** 2) ** 0.5
    links = {p[0]: set() for p in points}
    inside, rest = [points[0]], points[1:]
    while rest:                                    # Prim's spanning tree: every area reachable
        a, b = min(((a, b) for a in inside for b in rest), key=lambda e: dist(*e))
        links[a[0]].add(b[0]); links[b[0]].add(a[0])
        inside.append(b); rest.remove(b)
    for p in points:                               # and the two nearest, both ways
        for q in sorted((q for q in points if q is not p), key=lambda q: dist(p, q))[:2]:
            links[p[0]].add(q[0]); links[q[0]].add(p[0])
    out = ["rem *** Create strategic areas ***", "rem generated from the control points (OpenBF2 Android port)"]
    for i, (name, _, layer) in enumerate(points):
        out += [f"aiStrategicArea.createFromControlPoint {name} {601 + i} 50", f"aiStrategicArea.layer {layer}", ""]
    for name, (x, y, z), _ in points:
        out.append(f"aiStrategicArea.setActive {name}")
        out += [f"AIStrategicArea.addNeighbour {n}" for n in sorted(links[name])]
        out += ["aiStrategicArea.addObjectTypeFlag ControlPoint",
                f"AIStrategicArea.setOrderPosition Infantry {x:g}/{y:g}/{z:g}",
                f"AIStrategicArea.setOrderPosition Vehicle {x:g}/{y:g}/{z:g}",
                "aiStrategicArea.setSide 0", "aiStrategicArea.vehicleSearchRadius 10", ""]
    return "\r\n".join(out).encode("latin-1")


def targets(size):
    return ["gpm_coop"] + ([SP[size]] if size in SP else [])


def mode_block(text, mode):
    m = re.search(r'<mode\s+type="%s"\s*>.*?</mode>' % mode, text, re.S | re.I)
    return m.group(0) if m else None


def level(path):
    server = path / "server.zip"
    if not server.is_file():
        return []
    add, sizes = {}, []
    with zipfile.ZipFile(server) as z:
        names = {n.lower(): n for n in z.namelist()}
        # bots need the level's navigation data (AIPathFinding/ or GTSData/); without it they cannot move
        if not any(n.startswith(("aipathfinding/", "gtsdata/")) for n in names):
            return []
        for size in ("16", "32", "64"):
            objects = names.get(f"gamemodes/gpm_cq/{size}/gameplayobjects.con")
            if not objects:
                continue
            areas = names.get(f"gamemodes/gpm_cq/{size}/ai/strategicareas.ai") or \
                objects[:-len("GamePlayObjects.con")] + "AI/StrategicAreas.ai"
            area_data = z.read(areas) if areas.lower() in names else b""
            if b"createfromcontrolpoint" not in area_data.lower():
                area_data = strategic_areas(z.read(objects))   # conquest 32/64 ships empty areas
                if area_data is None:
                    continue
            sizes.append(size)
            for mode in targets(size):
                existing = names.get(f"gamemodes/{mode}/{size}/ai/strategicareas.ai")
                if f"gamemodes/{mode}/{size}/gameplayobjects.con" in names and existing and \
                        b"createfromcontrolpoint" in z.read(existing).lower():
                    continue
                for name, data in ((objects, z.read(objects)), (areas, area_data)):   # areas may be new
                    at = name.lower().index("gpm_cq/")
                    target = name[:at] + mode + "/" + name[at + 7:]
                    if target.lower() in names:      # never a second entry of the same name
                        continue
                    add[target] = data
    if add:
        with zipfile.ZipFile(server, "a", compression=zipfile.ZIP_STORED) as z:
            for name, data in add.items():
                z.writestr(name, data)
    info = path / "Info"
    descs = sorted(info.glob("*.desc")) if info.is_dir() else []
    if sizes and descs:
        desc(descs[0], info, sizes)
    return sorted(add)


def desc(path, info, sizes):
    text = path.read_text(encoding="latin-1")
    cq = mode_block(text, "gpm_cq")
    if not cq:
        return
    # ai="1" on conquest's sizes too: the Singleplayer screen lists those (16 only, as shipped), and its
    # 32/64 picks are played as sp2/sp3
    flagged = cq
    for size in sizes:
        # the Singleplayer screen's picture for a size: Info/sp1_<size>_menuMap.png
        png, sp_png = info / f"gpm_cq_{size}_menuMap.png", info / f"sp1_{size}_menuMap.png"
        if png.is_file() and not sp_png.exists():
            shutil.copyfile(png, sp_png)
        flagged = re.sub(r'<maptype(?![^>]*\bai=)([^>]*players="%s")' % size, r'<maptype ai="1"\1', flagged)
    if flagged != cq:
        text = text.replace(cq, flagged)
        cq = flagged
    for mode in ("gpm_coop", "sp2", "sp3"):
        block, entries = mode_block(text, mode), ""
        for size in sizes:
            if mode not in targets(size) or (block and re.search(f'players="{size}"', block)):
                continue
            for attrs, body in MAPTYPE.findall(cq):
                if f'players="{size}"' in attrs:
                    attrs = re.sub(r'\s*ai="[^"]*"', "", attrs)
                    entries += f'\t\t\t<maptype ai="1"{attrs}>{body}</maptype>\n'
                    png, copy = info / f"gpm_cq_{size}_menuMap.png", info / f"{mode}_{size}_menuMap.png"
                    if png.is_file() and not copy.exists():
                        shutil.copyfile(png, copy)
                    break
        if not entries:
            continue
        if block:
            end = text.index("</mode>", text.index(block) + 1)
            text = text[:end] + entries + "\t\t" + text[end:]
        else:
            end = text.index("</modes>")
            text = text[:end] + f'\t\t<mode type="{mode}">\n' + entries + "\t\t</mode>\n\t" + text[end:]
    path.write_text(text, encoding="latin-1")


def main():
    game = Path(sys.argv[1])
    if (game / MARK).exists():
        print("already applied")
        return
    for lvl in sorted(game.glob("mods/*/Levels/*")):
        if lvl.is_dir():
            added = level(lvl)
            if added:
                print(f"{lvl.relative_to(game)}: {len(added)} bot-layer files")
    (game / MARK).touch()


if __name__ == "__main__":
    main()
