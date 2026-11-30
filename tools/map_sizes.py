#!/usr/bin/env python3
"""Bots on every map size, for a copied Battlefield 2 installation (the PC twin of the app's MapSizes.java).

BF2 ships co-op (bots) only at 16 players and conquest at 16/32/64. For each level under <game>/mods/*/Levels
the conquest layouts and AI strategic areas of every size are added as co-op layers to the level's
server.zip, and Info/<level>.desc lists them with ai="1". Run it on a copy, never on the original install:

    tools/map_sizes.py out/content
"""
import re
import shutil
import sys
import zipfile
from pathlib import Path

SIZES = ("16", "32", "64")
MAPTYPE = re.compile(r"<maptype([^>]*)>(.*?)</maptype>", re.S)


def mode_block(text, mode):
    m = re.search(r'<mode\s+type="%s"\s*>.*?</mode>' % mode, text, re.S | re.I)
    return m.group(0) if m else None


def level(path):
    server = path / "server.zip"
    if not server.is_file():
        return []
    with zipfile.ZipFile(server) as z:
        names = {n.lower(): n for n in z.namelist()}
        add, sizes = {}, []
        for size in SIZES:
            objects = names.get(f"gamemodes/gpm_cq/{size}/gameplayobjects.con")
            areas = names.get(f"gamemodes/gpm_cq/{size}/ai/strategicareas.ai")
            if not objects or not areas:
                continue
            sizes.append(size)
            if f"gamemodes/gpm_coop/{size}/gameplayobjects.con" in names:
                continue
            for name in (objects, areas):
                at = name.lower().index("gpm_cq/")
                add[name[:at] + "gpm_coop/" + name[at + 7:]] = z.read(name)
    if add:
        with zipfile.ZipFile(server, "a", compression=zipfile.ZIP_STORED) as z:
            for name, data in add.items():
                z.writestr(name, data)
    descs = sorted((path / "Info").glob("*.desc")) if (path / "Info").is_dir() else []
    if not sizes or not descs:
        return sorted(add)
    desc = descs[0]
    text = desc.read_text(encoding="latin-1")
    cq, coop = mode_block(text, "gpm_cq"), mode_block(text, "gpm_coop")
    if not cq:
        return sorted(add)
    entries = ""
    for size in sizes:
        if coop and re.search(f'players="{size}"', coop):
            continue
        for attrs, body in MAPTYPE.findall(cq):
            if f'players="{size}"' in attrs:
                attrs = re.sub(r'\s*ai="[^"]*"', "", attrs)
                entries += f'\t\t\t<maptype ai="1"{attrs}>{body}</maptype>\n'
                png, coop_png = path / "Info" / f"gpm_cq_{size}_menuMap.png", path / "Info" / f"gpm_coop_{size}_menuMap.png"
                if png.is_file() and not coop_png.exists():
                    shutil.copyfile(png, coop_png)
                break
    if entries:
        if coop:
            end = text.index("</mode>", text.index(coop) + 1)
            text = text[:end] + entries + "\t\t" + text[end:]
        else:
            end = text.index("</modes>")
            text = text[:end] + '\t\t<mode type="gpm_coop">\n' + entries + "\t\t</mode>\n\t" + text[end:]
        desc.write_text(text, encoding="latin-1")
    return sorted(add)


def main():
    game = Path(sys.argv[1])
    done = game / ".mapsizes-v1"
    if done.exists():
        print("already applied")
        return
    for lvl in sorted(game.glob("mods/*/Levels/*")):
        if lvl.is_dir():
            added = level(lvl)
            if added:
                print(f"{lvl.relative_to(game)}: {len(added)} co-op files")
    done.touch()


if __name__ == "__main__":
    main()
