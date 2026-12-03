package io.github.sami16kazah.openbf2;

import java.io.File;
import java.io.FileOutputStream;

/**
 * Python packages a mod ships without their __init__.py. The game's Python (2.3) imports a folder only when it
 * holds one, and the game is set up with "import game.gamemodes.&lt;mode&gt;" from the mod's own python folder
 * first (python, mods/&lt;mod&gt;/python, mods/bf2/python). Alpha Project 0.2 ships game/gamemodes/ with its
 * gpm_cq.py and gpm_coop.py but no __init__.py, so no game mode loads ("failed to initialize gamemode") and
 * the game stops at the first map. A folder below a package (its parent has an __init__.py) that holds .py
 * files gets an empty __init__.py, which is what the mod's own imports need. Folders directly in python/ are
 * left alone: making one a package could hide a module of the same name in Battlefield 2's python folder.
 */
final class ModPython {
    private ModPython() {}

    /** Every installed mod's python folder; runs when Play is tapped. */
    static void apply(File game) {
        File[] mods = new File(game, "mods").listFiles();
        if (mods == null) return;
        for (File mod : mods) {
            File python = child(mod, "python", true);
            if (python == null) continue;
            File[] top = python.listFiles();
            if (top != null) for (File dir : top) if (dir.isDirectory() && isPackage(dir)) packages(dir, 0);
        }
    }

    /** Below a package: each folder with .py files becomes one, down to a few levels. */
    private static void packages(File pkg, int depth) {
        if (depth > 6) return;
        File[] kids = pkg.listFiles();
        if (kids == null) return;
        for (File dir : kids) {
            if (!dir.isDirectory()) continue;
            if (!isPackage(dir) && hasPython(dir)) {
                try {
                    new FileOutputStream(new File(dir, "__init__.py")).close();
                } catch (Exception ignored) {
                    continue;
                }
            }
            if (isPackage(dir)) packages(dir, depth + 1);
        }
    }

    private static boolean isPackage(File dir) {
        return child(dir, "__init__.py", false) != null || child(dir, "__init__.pyc", false) != null;
    }

    private static boolean hasPython(File dir) {
        File[] kids = dir.listFiles();
        if (kids != null) for (File k : kids) if (k.isFile() && k.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".py")) return true;
        return false;
    }

    private static File child(File dir, String name, boolean directory) {
        File[] kids = dir.listFiles();
        if (kids != null) for (File k : kids)
            if (k.getName().equalsIgnoreCase(name) && (directory ? k.isDirectory() : k.isFile())) return k;
        return null;
    }
}
