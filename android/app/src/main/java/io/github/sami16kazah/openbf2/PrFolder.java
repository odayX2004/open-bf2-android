package io.github.sami16kazah.openbf2;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * Takes Project Reality: BF2 from a folder where it is already unpacked, by copying or moving it: the "pr" folder this
 * app's own import makes (a PC copy of it), or the folder the mod's installer made on Windows (with mods, python and
 * pylib-2.7.12.zip in it). The files go to the same places as from the installer (PrImport), and Windows programs are
 * left out. What the app has already is kept, so maps can be added this way too.
 */
final class PrFolder {
    private static final int MAX_DEPTH = 4;

    private static final class Item {
        final SourceFolder.Node node;
        final String place;

        Item(SourceFolder.Node node, String place) {
            this.node = node;
            this.place = place;
        }
    }

    private final SourceFolder source;
    private final File game;
    private final List<Item> work = new ArrayList<>();
    private final Set<String> maps = new TreeSet<>();
    private final Set<String> present = new HashSet<>();                 // every file of the folder, by its lower-case place
    private SourceFolder.Node names;                                     // the folder's own list of files (PrImport)
    private long total;
    volatile boolean stop;

    /** The mod in a picked folder or up to four folders below it, or null. */
    static PrFolder find(SourceFolder source, File game) throws IOException {
        SourceFolder.Node top = source.root();
        SourceFolder.Node[] found = search(source, top, null, null, 0);
        return found == null ? null : new PrFolder(source, game, found[0], found[1]);
    }

    /** {the mod's folder, the folder holding mods/ or null}. */
    private static SourceFolder.Node[] search(SourceFolder source, SourceFolder.Node dir, SourceFolder.Node parent,
            SourceFolder.Node grandparent, int depth) throws IOException {
        List<SourceFolder.Node> kids = source.list(dir.id);
        boolean desc = false, own = false;
        for (SourceFolder.Node k : kids) {
            if (!k.dir && k.name.equalsIgnoreCase("mod.desc")) desc = true;
            if (k.dir && k.name.equalsIgnoreCase("openbf2")) own = true;
        }
        if (desc) {
            if (!own && !dir.name.equalsIgnoreCase(PrImport.MOD_NAME)) return null;             // another mod
            return new SourceFolder.Node[] {dir, parent != null && parent.name.equalsIgnoreCase("mods") ? grandparent : null};
        }
        if (depth >= MAX_DEPTH) return null;
        for (SourceFolder.Node k : kids) {
            SourceFolder.Node[] found = k.dir ? search(source, k, dir, parent, depth + 1) : null;
            if (found != null) return found;
        }
        return null;
    }

    private PrFolder(SourceFolder source, File game, SourceFolder.Node mod, SourceFolder.Node app) throws IOException {
        this.source = source;
        this.game = game;
        collect(mod, "{app}/mods/pr/");
        if (app != null)
            for (SourceFolder.Node k : source.list(app.id)) {
                String path = "{app}/" + k.name;
                if (k.dir && (k.name.equalsIgnoreCase("python") || k.name.equalsIgnoreCase("admin"))) collect(k, path + "/");
                else if (!k.dir) add(k, path);
            }
        String library = PrImport.FOLDER + "/openbf2/pylib-2.7.12.zip";
        boolean complete = new File(game, library).isFile();
        for (Item i : work) complete |= i.place.equalsIgnoreCase(library);
        if (!complete)
            throw new IOException("that folder has no pylib-2.7.12.zip; choose the folder that holds \"mods\", \"python\" and "
                    + "pylib-2.7.12.zip, not a folder inside it");
        if (names != null) checkList();
    }

    /** A copy over USB can miss files: compares the folder with the list the unpacking left in it. Maps that are left out
     *  as a whole are the player's choice; what is not here but in the app already was moved before. */
    private void checkList() throws IOException {
        String levels = (PrImport.FOLDER + "/levels/").toLowerCase(Locale.ROOT);
        Set<String> here = new HashSet<>();
        for (String p : present) if (p.startsWith(levels)) here.add(p.split("/")[3]);
        java.io.ByteArrayOutputStream text = new java.io.ByteArrayOutputStream();
        try (java.io.InputStream in = source.open(names)) {
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) text.write(buf, 0, n);
        }
        int missing = 0;
        String first = null;
        for (String line : new String(text.toByteArray(), StandardCharsets.UTF_8).split("\n")) {
            String place = line.trim(), lower = place.toLowerCase(Locale.ROOT);
            if (place.isEmpty() || present.contains(lower) || new File(game, place).isFile()) continue;
            if (lower.startsWith(levels) && !here.contains(lower.split("/")[3])) continue;
            missing++;
            if (first == null) first = place;
        }
        if (missing > 0)
            throw new IOException("that folder is not complete: " + missing + (missing == 1 ? " file is" : " files are")
                    + " missing (" + first + "); copy it to the phone again");
    }

    private void collect(SourceFolder.Node dir, String path) throws IOException {
        for (SourceFolder.Node k : source.list(dir.id)) {
            if (k.dir) collect(k, path + k.name + "/");
            else add(k, path + k.name);
        }
    }

    private void add(SourceFolder.Node file, String path) {
        String place = PrImport.place(path);
        if (place == null || place.endsWith(".part") || place.endsWith(".moving")) return;
        if (place.equalsIgnoreCase(PrImport.FOLDER + "/openbf2/installed.txt")) {
            names = file;
            return;
        }
        present.add(place.toLowerCase(Locale.ROOT));
        // in a playable mod only what is missing is added: its settings may have been changed
        if (PrImport.installed(game) && new File(game, place).exists()) return;
        String[] parts = place.split("/");
        if (parts.length > 4 && parts[2].equalsIgnoreCase("levels")) maps.add(parts[3]);
        work.add(new Item(file, place));
        total += Math.max(0, file.size);
    }

    /** What is still to be taken: bytes, and the maps among it. */
    long size() { return total; }
    int maps() { return maps.size(); }
    boolean nothing() { return work.isEmpty(); }

    void take(boolean move, ModImport.Progress progress) throws IOException {
        long needed = move ? SourceFolder.MOVE_SPACE : total + (200L << 20), free = PrImport.free(game);
        if (needed > free)
            throw new IOException("not enough free storage: " + PrImport.gb(needed) + " are needed, " + PrImport.gb(free)
                    + " are free" + (move ? "" : " (Move needs less)"));
        File base = new File(game, PrImport.FOLDER + "/openbf2");
        if (!base.isDirectory() && !base.mkdirs()) throw new IOException("cannot create " + base);
        // mod.desc last: a mod that is only partly there is never offered
        Item desc = null;
        List<Item> order = new ArrayList<>();
        for (Item i : work) if (i.place.equalsIgnoreCase(PrImport.FOLDER + "/mod.desc")) desc = i; else order.add(i);
        if (desc != null) order.add(desc);
        final long all = Math.max(total, 1), started = System.currentTimeMillis();
        final long[] done = new long[2];                                 // taken, last shown
        final String what = move ? "Moving" : "Copying";
        Set<String> listed = new HashSet<>();
        File list = new File(base, "installed.txt");
        if (list.isFile()) listed.addAll(java.nio.file.Files.readAllLines(list.toPath(), StandardCharsets.UTF_8));
        try (FileOutputStream names = new FileOutputStream(list, true)) {
            for (Item i : order) {
                if (stop) throw new IOException("stopped; choose the folder again to go on");
                File out = new File(game, i.place);
                if (!move && i.node.size >= 0 && listed.contains(i.place) && out.length() == i.node.size) {
                    done[0] += i.node.size;                              // from a copy that was stopped
                    continue;
                }
                source.take(i.node, out, move, n -> {
                    if (stop) throw new IOException("stopped; choose the folder again to go on");
                    done[0] += n;
                    if (done[0] - done[1] < (8 << 20)) return;
                    done[1] = done[0];
                    long seconds = (System.currentTimeMillis() - started) / 1000;
                    String left = seconds < 20 ? "" : ", about " + Math.max(1, (all - done[0]) * seconds / done[0] / 60) + " min left";
                    progress.report(what + " Project Reality: " + PrImport.gb(done[0]) + " of " + PrImport.gb(all) + left + "\n" + i.node.name);
                });
                if (listed.add(i.place)) names.write((i.place + "\n").getBytes(StandardCharsets.UTF_8));
            }
        }
    }
}
