#!/usr/bin/env python3
"""Bots on every map size, for a copied Battlefield 2 installation (the PC twin of the app's MapSizes.java).

BF2 ships bot layers (co-op, singleplayer sp1) only at 16 players and conquest at 16/32/64. For each
level under <game>/mods/*/Levels, every conquest size with AI strategic areas is copied to
  - co-op (gpm_coop/<size>): multiplayer/LAN games with bots, and
  - singleplayer: sp2 (32 players) and sp3 (64) - the engine picks sp1/sp2/sp3 by player count,
in the level's server.zip, and Info/<level>.desc lists them with ai="1". Idempotent. Run it on a copy,
never on the original install:

v7: the generated areas name each control point by its own id (ObjectTemplate.controlPointId). Up to v6
they were numbered 601, 602, ...; the engine drops an area whose control point does not exist, so the bots
of every generated layer never spawned. A v7 run replaces what an earlier version generated (areas files
with GENERATED in them) and layouts without control points (the stubs some levels ship), rewriting
server.zip without the old entries (the engine reads the first entry of a name).

v9: the shipped navigation data (AIPathFinding) covers only the 16-player area, so bots could not move on
the 32/64 conquest layouts. 32/64-player bot layers now copy the level's 16-player bot layout (DICE's areas)
and more bots play the area they can move in. Generated areas (all on layer 1: the engine links neighbours
only within one layer) remain only for levels without one.

v10: a 32/64 bot layer that came with the level or an addon (community 64-player co-op maps bring their own
navigation data for the whole map) is never replaced, and singleplayer at that size copies it.

v11: the desc edited is Info/<level>.desc (FuShe Pass and Dalian Plant ship a second, <level>_AI.desc). A layout
that only repeats conquest's without hand-made areas (a pack's co-op layers) gets the best bot layer in the first
pass, and shipped objects keep their regenerated areas, so a second pass changes nothing.

v12: bots need the level's AI setup (AI/AI.ai, whose ai.init gives the AI the terrain) as well as its navigation
data (AIPathFinding/). Up to v11 a GTSData/ folder counted as navigation, but it holds only the meshes navigation
is built from: Desert Conflict's Highway Tampa has it and no AI.ai, got bot layers, and its bot games crashed at
load. A level without both gets no bot layers, and its desc's bot listings (ai="1", co-op, sp2, sp3) are removed.
The Info folder is found in any case (Desert Conflict has "info").

    tools/map_sizes.py out/content
"""
import re
import shutil
import sys
import zipfile
from pathlib import Path

MARK = ".mapsizes-v12"
GENERATED = b"generated from the control points (OpenBF2 Android port)"
SP = {"32": "sp2", "64": "sp3"}          # sp1 (16) ships with the game
MAPTYPE = re.compile(r"<maptype([^>]*)>(.*?)</maptype>", re.S)


def control_point_ids(text):
    """Each control point template's ObjectTemplate.controlPointId, by lower-case template name. A template
    block starts at ObjectTemplate.create/activeSafe and ends at the next one or at Object.create; spawn
    points carry setControlPointId, which the exact property name leaves out."""
    ids, current = {}, None
    for line in text.split("\n"):
        m = re.match(r"\s*ObjectTemplate\.(?:create|activeSafe)\s+(\S+)\s+(\S+)", line, re.I)
        if m:
            current = m.group(2).lower() if m.group(1).lower() == "controlpoint" else None
            continue
        if re.match(r"\s*Object\.create\s", line, re.I):
            current = None
            continue
        m = re.match(r"\s*ObjectTemplate\.controlPointId\s+(-?\d+)", line, re.I) if current else None
        if m:
            ids[current] = int(m.group(1))
    return ids


def strategic_areas(objects):
    """AI strategic areas for a layout that ships none (conquest 32/64): one per control point, named by the
    point's own id (what the engine binds an area to), on the point's layer, linked to its neighbours (a
    spanning tree plus each point's two nearest). Points without an id are left out."""
    text = objects.decode("latin-1").replace("\r", "")
    ids = control_point_ids(text)
    points, used = [], set()
    for m in re.finditer(r"Object\.create\s+(\S+)\s*\n(.*?)(?=\n\s*\n|\n\s*rem|\Z)", text, re.S):
        cp = ids.get(m.group(1).lower())
        if cp is None or cp < 0 or cp in used:     # not a control point, no id, or placed twice
            continue
        pos = re.search(r"Object\.absolutePosition\s+(\S+)/(\S+)/(\S+)", m.group(2))
        layer = re.search(r"Object\.layer\s+(\d+)", m.group(2))
        if pos:
            used.add(cp)
            points.append((m.group(1), tuple(float(v) for v in pos.groups()), layer.group(1) if layer else "1", cp))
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
    for name, _, _layer, cp in points:
        # AIStrategicObjectManager::addNeighbour drops links between differing layers; use layer 1.
        out += [f"aiStrategicArea.createFromControlPoint {name} {cp} 50", "aiStrategicArea.layer 1", ""]
    for name, (x, y, z), _, _ in points:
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


def has_control_points(objects):
    return re.search(rb"ObjectTemplate\.create\s+ControlPoint\s+\S", objects) is not None


def resolves(objects, areas):
    """Every control-point area names a control point the layout defines, and there is at least one area."""
    ids = set(control_point_ids(objects.decode("latin-1").replace("\r", "")).values())
    text = areas.decode("latin-1")
    found = [int(i) for i in re.findall(r"createFromControlPoint\s+\S+\s+(-?\d+)", text, re.I)]
    if any(i not in ids for i in found):
        return False
    return bool(found) or "aistrategicarea.create " in text.lower()


def copy_of16(z, names, objects):
    """The objects are a copy of one of the level's 16-player layouts (what v9 wrote for 32/64)."""
    for src in ("sp1", "gpm_coop", "gpm_cq"):
        o = names.get(f"gamemodes/{src}/16/gameplayobjects.con")
        if o and z.read(o) == objects:
            return True
    return False


def shipped_layer(z, names, mode, size):
    """The other bot mode's layer of this size (sp2/sp3 for co-op, co-op for singleplayer) when the level or
    an addon ships it with hand-made areas that hold; None otherwise."""
    if size == "16":
        return None
    other = ("sp2" if size == "32" else "sp3") if mode == "gpm_coop" else "gpm_coop"
    o, a = names.get(f"gamemodes/{other}/{size}/gameplayobjects.con"), names.get(f"gamemodes/{other}/{size}/ai/strategicareas.ai")
    if not o or not a:
        return None
    objects, areas = z.read(o), z.read(a)
    if GENERATED in areas or not has_control_points(objects) or copy_of16(z, names, objects) or not resolves(objects, areas):
        return None
    return objects, areas


def bot_layout16(z, names, mode, size):
    """The 16-player bot layout to play at 32/64 players: (objects, areas) of sp1/16 or gpm_coop/16 (co-op first
    for co-op) when its hand-made areas all name its control points; else conquest's 16-player layout with its
    own areas when they hold, otherwise generated ones. Never the layer being written itself."""
    for src in (("gpm_coop", "sp1") if mode == "gpm_coop" else ("sp1", "gpm_coop")):
        if src == mode and size == "16":
            continue
        o, a = names.get(f"gamemodes/{src}/16/gameplayobjects.con"), names.get(f"gamemodes/{src}/16/ai/strategicareas.ai")
        if not o or not a:
            continue
        objects, areas = z.read(o), z.read(a)
        if GENERATED not in areas and has_control_points(objects) and resolves(objects, areas):
            return objects, areas
    o = names.get("gamemodes/gpm_cq/16/gameplayobjects.con")
    if not o or size == "16":
        return None
    objects = z.read(o)
    a = names.get("gamemodes/gpm_cq/16/ai/strategicareas.ai")
    areas = z.read(a) if a else None
    if areas is None or GENERATED in areas or not resolves(objects, areas):
        areas = strategic_areas(objects)
    return (objects, areas) if areas else None


def level(path):
    server = path / "server.zip"
    if not server.is_file():
        return []
    add, drop, sizes = {}, set(), []
    with zipfile.ZipFile(server) as z:
        names = {}
        for n in z.namelist():                     # the engine reads the first entry of a name
            names.setdefault(n.lower(), n)
        # bots need the level's AI setup (AI/AI.ai) and navigation data (AIPathFinding/); GTSData/ alone is only
        # what navigation is built from. Without them a bot game cannot load, so none is listed.
        if not any(n.startswith("aipathfinding/") for n in names) or "ai/ai.ai" not in names:
            unlist(path)
            return []
        for size in ("16", "32", "64"):
            objects = names.get(f"gamemodes/gpm_cq/{size}/gameplayobjects.con")
            if not objects:
                continue
            areas = names.get(f"gamemodes/gpm_cq/{size}/ai/strategicareas.ai") or \
                objects[:-len("GamePlayObjects.con")] + "AI/StrategicAreas.ai"
            object_data = z.read(objects)
            cq_areas = z.read(areas) if areas.lower() in names else b""
            retail_areas = b"createfromcontrolpoint" in cq_areas.lower() and GENERATED not in cq_areas
            listed = False
            for mode in targets(size):
                target_objects, target_areas = (n[:n.lower().index("gpm_cq/")] + mode + "/" + n[n.lower().index("gpm_cq/") + 7:]
                                                for n in (objects, areas))
                old_objects, old_areas = names.get(target_objects.lower()), names.get(target_areas.lower())
                old_object_data = z.read(old_objects) if old_objects else None
                old_area_data = z.read(old_areas) if old_areas else None
                # a layout without control points is an empty placeholder (Dragon Valley, Highway Tampa)
                stub = old_object_data is not None and not has_control_points(old_object_data)
                # objects that get the best bot layer below: what an earlier version wrote here (at 32/64 a copy
                # of a 16-player layout), or conquest's layout repeated without hand-made areas (a pack that copied
                # conquest to co-op without areas: Morning Breeze). Any other objects came with the level or an
                # addon (a community 32/64 layer brings its own navigation data) and are kept; generated areas
                # beside them are what an earlier pass made for them, and are remade.
                generated_areas = old_area_data is not None and GENERATED in old_area_data
                our_objects = (size != "16" and old_object_data is not None and copy_of16(z, names, old_object_data)) \
                    or (old_object_data == object_data and (old_area_data is None or generated_areas))
                if old_object_data is not None and not stub and not our_objects:
                    if old_area_data is not None and not generated_areas:
                        listed = True
                        continue
                    new_objects, new_areas = old_object_data, strategic_areas(old_object_data)
                elif retail_areas:
                    new_objects, new_areas = object_data, cq_areas   # DICE made bot areas for this size
                else:
                    # the shipped navigation data covers only the 16-player area: 32/64-player bot games play
                    # the 16-player bot layout with more bots (generated areas only as the last resort)
                    bots = shipped_layer(z, names, mode, size) or bot_layout16(z, names, mode, size)
                    new_objects, new_areas = bots if bots else (object_data, strategic_areas(object_data))
                if new_areas is None:             # no usable layer of this size: left as it was
                    continue
                if new_objects != old_object_data:
                    add[target_objects] = new_objects
                    if old_objects:
                        drop.add(old_objects.lower())
                if new_areas != old_area_data:    # what this version writes already there stays
                    add[target_areas] = new_areas
                    if old_areas:
                        drop.add(old_areas.lower())
                listed = True
            if listed:
                sizes.append(size)
    if add:
        rewrite(server, add, drop)
    found = desc_file(path)
    if sizes and found:
        desc(found, found.parent, sizes)
    return sorted(add)


def desc_file(path):
    """The Info/*.desc the game reads: Info/<level>.desc, or the first one when none has that name."""
    infos = [d for d in path.iterdir() if d.is_dir() and d.name.lower() == "info"]
    descs = sorted(f for f in infos[0].iterdir() if f.name.lower().endswith(".desc")) if infos else []
    # some levels ship a second one beside it (FuShe Pass, Dalian Plant: <level>_AI.desc)
    named = [d for d in descs if d.name.lower() == (path.name + ".desc").lower()]
    return (named or descs or [None])[0]


def unlist(path):
    """A level bots cannot play: its desc lists no bot game (no ai="1", no co-op, sp2 or sp3 entries)."""
    found = desc_file(path)
    if not found:
        return
    text = found.read_bytes().decode("latin-1")         # line endings kept as they are
    out = re.sub(r'(<maptype[^>]*?)\s+ai="1"', r"\1", text)
    for mode in ("gpm_coop", "sp2", "sp3"):
        out = re.sub(r'(?is)[ \t]*<mode\s+type="' + mode + r'"\s*>.*?</mode>[ \t]*\r?\n?', "", out)
    if out != text:
        found.write_bytes(out.encode("latin-1"))


def rewrite(server, add, drop):
    """server.zip without the entries named in drop (lower case), plus the new ones (stored)."""
    tmp = server.with_name(server.name + ".tmp")
    with zipfile.ZipFile(server) as src, zipfile.ZipFile(tmp, "w") as out:
        for info in src.infolist():
            if info.filename.lower() in drop:
                continue
            out.writestr(info, src.read(info), compress_type=info.compress_type)
        for name, data in add.items():
            out.writestr(name, data, compress_type=zipfile.ZIP_STORED)
    tmp.replace(server)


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
    # "Levels" in DICE's mods, "levels" in some others (the app's MapSizes.java matches either)
    level_dirs = [d for mod in sorted(game.glob("mods/*")) if mod.is_dir()
                  for d in mod.iterdir() if d.is_dir() and d.name.lower() == "levels"]
    for lvl in sorted(l for d in level_dirs for l in d.iterdir()):
        if lvl.is_dir():
            added = level(lvl)
            if added:
                print(f"{lvl.relative_to(game)}: {len(added)} bot-layer files")
    (game / MARK).touch()


if __name__ == "__main__":
    main()
