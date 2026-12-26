package io.github.sami16kazah.openbf2;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Locale;

/** Takes an installed Battlefield 2 from a picked folder into the app, by copying or moving it (SourceFolder). */
final class GameFolder {
    static final String[] NEEDED_DIRS = {"mods", "python"};
    static final String[] NEEDED_FILES = {"pylib-2.3.4.zip"};
    private static final String[] OPTIONAL_DIRS = {"Settings"};
    private static final String[] OPTIONAL_FILES = {"00000000.256"};

    interface Progress { void report(long bytes, String file); }

    private final SourceFolder source;
    private final File game;
    private final boolean move;
    private final Progress progress;
    private long taken, shown, largest;

    private GameFolder(SourceFolder source, File game, boolean move, Progress progress) {
        this.source = source;
        this.game = game;
        this.move = move;
        this.progress = progress;
    }

    /** False when neither the picked folder nor one directly in it (e.g. "Game Files") holds the game. */
    static boolean take(SourceFolder source, File game, boolean move, Progress progress) throws Exception {
        return new GameFolder(source, game, move, progress).folder(source.root().id, 0);
    }

    private static boolean contains(String[] names, SourceFolder.Node n) {
        for (String s : names) if (s.equalsIgnoreCase(n.name)) return true;
        return false;
    }

    /** What the engine needs of the installation's top folder. */
    private static boolean wanted(SourceFolder.Node k) {
        return k.dir ? contains(NEEDED_DIRS, k) || contains(OPTIONAL_DIRS, k) : contains(NEEDED_FILES, k) || contains(OPTIONAL_FILES, k);
    }

    private static boolean windowsProgram(SourceFolder.Node k) {
        String lower = k.name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".exe") || lower.endsWith(".dll");
    }

    private boolean folder(String id, int depth) throws Exception {
        List<SourceFolder.Node> kids = source.list(id);
        int hits = 0;
        for (SourceFolder.Node k : kids) if (k.dir && contains(NEEDED_DIRS, k)) hits++;
        if (hits < NEEDED_DIRS.length) {
            if (depth >= 1) return false;
            for (SourceFolder.Node k : kids) if (k.dir && folder(k.id, depth + 1)) return true;
            return false;
        }
        if (!game.isDirectory() && !game.mkdirs()) throw new IOException("cannot create " + game);
        long needed = SourceFolder.MOVE_SPACE, free = PrImport.free(game);
        if (!move) for (SourceFolder.Node k : kids) if (wanted(k)) needed += size(k, new File(game, k.name));
        needed += largest;                                               // a file is replaced once its copy is complete
        if (needed > free)
            throw new IOException("not enough free storage: " + PrImport.gb(needed) + " are needed, " + PrImport.gb(free)
                    + " are free" + (move ? "" : " (Move needs less)"));
        File mark = new File(game, ".copying");
        if (mark.isDirectory()) mark.delete();                           // "Import the game files again" makes it a folder
        new FileOutputStream(mark).close();
        MapSizes.reset(game);                                            // the fresh level archives get their bot layers again
        for (SourceFolder.Node k : kids) if (wanted(k)) tree(k, new File(game, k.name));
        mark.delete();
        return true;
    }

    /** What a copy adds to the storage: a file that is in the app already is replaced. */
    private long size(SourceFolder.Node n, File out) throws IOException {
        if (!n.dir) {
            if (windowsProgram(n)) return 0;
            if (out.exists()) largest = Math.max(largest, n.size);
            return Math.max(0, n.size - out.length());
        }
        long sum = 0;
        for (SourceFolder.Node k : source.list(n.id)) sum += size(k, new File(out, k.name));
        return sum;
    }

    private void tree(SourceFolder.Node n, File out) throws IOException {
        if (n.dir) {
            if (!out.isDirectory() && !out.mkdirs()) throw new IOException("cannot create " + out);
            for (SourceFolder.Node k : source.list(n.id)) if (!windowsProgram(k)) tree(k, new File(out, k.name));
            return;
        }
        source.take(n, out, move, bytes -> {
            taken += bytes;
            if (taken - shown < (4 << 20)) return;
            shown = taken;
            progress.report(taken, n.name);
        });
    }
}
