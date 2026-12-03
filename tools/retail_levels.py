#!/usr/bin/env python3
"""The original (retail) server.zip of every Battlefield 2 and Special Forces map, for joining internet servers.

Public servers that check content compare a player's level archives (the map's client.zip and server.zip) with
DICE's fingerprints (the map's archive.md5). The port's bot layers (MapSizes on the phone, map_sizes.py on a
PC) and community map packs change server.zip, so such servers refused the phone ("modified content"), and
servers that do not check sent objects that did not match it ("Networkable already added"). The engine mounts
<map>/server_retail.zip instead of server.zip when it joins another game's server and both give the same
layer (GameLogic.cpp, chooseServerArchive); the launcher's "Add online map files" puts the files there.

The retail files come from the free Battlefield 2 1.50 dedicated server (the container image
startersclan/docker-bf2:v1.5.3153.0, pulled with podman or docker); the server is not run. With --install, each
map is checked: the level hash of the install's client.zip and the retail server.zip (ChecksumContext's
sampling) must match every challenge ordinal of the map's archive.md5.

    tools/retail_levels.py [--install "<BF2 folder>"] [--out out/retail-levels] [--into out/content]

writes <out>/<mod>/<map>/server.zip and archive.md5, and <out>/OpenBF2-online-maps.zip (entries
<mod>/<map>/server.zip) for the launcher. --into puts each map's file into a game folder on this PC (the PC
build's copy, out/content) as mods/<mod>/Levels/<map>/server_retail.zip, as the launcher does on a phone.
"""
import argparse
import hashlib
import os
import shutil
import subprocess
import sys
import zipfile

IMAGE = "docker.io/startersclan/docker-bf2:v1.5.3153.0"
MODS = ("bf2", "xpack")


def engine():
    for tool in ("podman", "docker"):
        if shutil.which(tool):
            return tool
    sys.exit("needs podman or docker")


def extract(out):
    tool = engine()
    subprocess.run([tool, "pull", IMAGE], check=True)
    cid = subprocess.run([tool, "create", "--entrypoint", "/bin/true", IMAGE], check=True,
                         capture_output=True, text=True).stdout.strip()
    try:
        for mod in MODS:
            target = os.path.join(out, mod)
            shutil.rmtree(target, ignore_errors=True)
            subprocess.run([tool, "cp", f"{cid}:/server/bf2/mods/{mod}/levels", target], check=True)
    finally:
        subprocess.run([tool, "rm", cid], check=False, capture_output=True)


def level_hash(files, ordinal):
    """ChecksumContext::runArchiveChecksum's level pass: every tenth 16 KB block from the ordinal, then the size."""
    md5 = hashlib.md5()
    for path in files:
        size = os.path.getsize(path)
        with open(path, "rb") as f:
            n = ordinal
            while n < (size >> 14) + 1:
                f.seek(n << 14)
                data = f.read(0x4000)
                if data:
                    md5.update(data)
                n += 10
        md5.update(b"%d" % size)
    return md5.hexdigest()


def verify(out, install):
    bad = 0
    for mod in MODS:
        levels = os.path.join(install, "mods", mod, "Levels")
        have = {d.lower(): os.path.join(levels, d) for d in os.listdir(levels)} if os.path.isdir(levels) else {}
        for name in sorted(os.listdir(os.path.join(out, mod))):
            client = None
            if name in have:
                found = [f for f in os.listdir(have[name]) if f.lower() == "client.zip"]
                client = os.path.join(have[name], found[0]) if found else None
            if not client:
                print(f"{mod}/{name}: no client.zip in the install")
                continue
            want = {}
            for line in open(os.path.join(out, mod, name, "archive.md5")):
                parts = line.split()
                if len(parts) == 3:
                    want[int(parts[1])] = parts[2]
            server = os.path.join(out, mod, name, "server.zip")
            ok = sum(level_hash([client, server], o) == h for o, h in want.items())
            print(f"{mod}/{name}: {ok}/{len(want)} fingerprints match")
            bad += ok != len(want)
    return bad


def package(out):
    path = os.path.join(out, "OpenBF2-online-maps.zip")
    with zipfile.ZipFile(path, "w", zipfile.ZIP_STORED) as z:   # zip files inside: stored, exactly as they are
        for mod in MODS:
            for name in sorted(os.listdir(os.path.join(out, mod))):
                server = os.path.join(out, mod, name, "server.zip")
                if os.path.isfile(server):
                    z.write(server, f"{mod}/{name}/server.zip")
    return path


def install_into(out, game):
    """Each retail server.zip as server_retail.zip in the game folder's map of the same name (any case)."""
    placed = 0
    for mod in MODS:
        levels = None
        mod_dir = os.path.join(game, "mods", mod)
        if os.path.isdir(mod_dir):
            found = [d for d in os.listdir(mod_dir) if d.lower() == "levels"]
            levels = os.path.join(mod_dir, found[0]) if found else None
        have = {d.lower(): os.path.join(levels, d) for d in os.listdir(levels)} if levels else {}
        for name in sorted(os.listdir(os.path.join(out, mod))):
            source = os.path.join(out, mod, name, "server.zip")
            if name not in have or not os.path.isfile(source):
                continue
            target = os.path.join(have[name], "server_retail.zip")
            shutil.copyfile(source, target + ".tmp")
            os.replace(target + ".tmp", target)
            placed += 1
    print(f"{placed} maps in {game} have server_retail.zip")


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--install", help="a Battlefield 2 folder (with mods/) whose client.zip files are checked")
    parser.add_argument("--out", default="out/retail-levels")
    parser.add_argument("--skip-extract", action="store_true", help="use what --out already holds")
    parser.add_argument("--into", help="a game folder on this PC (out/content) that gets server_retail.zip per map")
    args = parser.parse_args()
    os.makedirs(args.out, exist_ok=True)
    if not args.skip_extract:
        extract(args.out)
    if args.install and verify(args.out, args.install):
        print("some maps differ: their client.zip is not the original one")
    print(package(args.out))
    if args.into:
        install_into(args.out, args.into)


if __name__ == "__main__":
    main()
