#!/usr/bin/env python3
"""embed.py <out.inc> <module.py>... : the stand-in Python modules as C++ {name, source} pairs."""
import os
import sys

out, files = sys.argv[1], sys.argv[2:]
os.makedirs(os.path.dirname(out), exist_ok=True)
with open(out, "w") as inc:
    for path in files:
        name = os.path.basename(path)[:-3]
        if name.startswith("game_"):
            name = "game." + name[5:]
        text = open(path).read()
        assert ')PY"' not in text
        inc.write('{"%s",\n' % name)
        for i in range(0, len(text), 8000):
            inc.write('R"PY(%s)PY"\n' % text[i:i + 8000])
        inc.write('},\n')
