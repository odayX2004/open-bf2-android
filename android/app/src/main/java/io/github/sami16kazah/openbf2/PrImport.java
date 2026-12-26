package io.github.sami16kazah.openbf2;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Unpacks Project Reality: BF2 from its own Windows installer (setup.exe with setup-1.bin, setup-2.bin... in a
 * folder on the phone) into mods/pr: the mod itself and the maps the player picks. The installer's files for the
 * game's own folder (its Python library, python/, admin/) go to mods/pr/openbf2, since Battlefield 2's own may be
 * beside it and differ. Windows programs are left out. What is unpacked is listed in mods/pr/openbf2/installed.txt,
 * so a stopped import goes on where it was and maps can be added later; mod.desc comes last, so a half-unpacked mod
 * is never offered.
 */
final class PrImport implements AutoCloseable {
    static final String MOD_NAME = "pr", FOLDER = "mods/" + MOD_NAME;
    private static final String MOD = "{app}/mods/pr/", LEVELS = MOD + "levels/", DESC = MOD + "mod.desc";
    /** Files of the installer's top folder the engine's Project Reality variant reads. */
    private static final String[] OWN = {"{app}/python/", "{app}/admin/", "{app}/pylib-2.7.12.zip"};

    /** A map of the installer: its folder, its size and the player sizes it has bots for. */
    static final class Level {
        final String folder;
        long size;
        final Set<Integer> bots = new java.util.TreeSet<>();
        boolean installed;

        Level(String folder) { this.folder = folder; }
    }

    private final File game, base;
    private final List<AutoCloseable> open;
    private final InnoInstaller installer;
    private final InnoInstaller.Data[] slices;
    private final Map<String, Level> levels = new TreeMap<>();
    private final Set<String> done = new HashSet<>();
    private long coreSize, coreLeft;
    volatile boolean stop;

    /** The mod is unpacked and can be played. */
    static boolean installed(File game) {
        return new File(game, FOLDER + "/mod.desc").isFile();
    }

    /** Deletes the mod, mod.desc first: a removal that is interrupted leaves nothing that looks installed. */
    static void remove(File game) {
        File mod = new File(game, FOLDER);
        new File(mod, "mod.desc").delete();
        delete(mod);
    }

    private static void delete(File f) {
        File[] kids = Files.isSymbolicLink(f.toPath()) ? null : f.listFiles();
        if (kids != null) for (File k : kids) delete(k);
        f.delete();
    }

    /** Opens the installer in a picked folder (or in a folder directly in it). */
    static PrImport open(ContentResolver resolver, Uri tree, File game) throws Exception {
        Map<String, Uri> files = find(resolver, tree, DocumentsContract.getTreeDocumentId(tree), 0);
        if (files == null) throw new IOException("no setup.exe with a setup-1.bin and no unpacked Project Reality in that folder");
        List<AutoCloseable> open = new ArrayList<>();
        try {
            InnoInstaller.Data setup = data(resolver, files.get("setup.exe"), open);
            List<InnoInstaller.Data> parts = new ArrayList<>();
            for (int i = 1; files.containsKey("setup-" + i + ".bin"); i++)
                parts.add(data(resolver, files.get("setup-" + i + ".bin"), open));
            return new PrImport(setup, parts.toArray(new InnoInstaller.Data[0]), open, game);
        } catch (Exception e) {
            for (AutoCloseable c : open) c.close();
            throw e;
        }
    }

    /** The installer's setup.exe and setup-1.bin, setup-2.bin...; the files in `open` are closed with this import. */
    PrImport(InnoInstaller.Data setup, InnoInstaller.Data[] slices, List<AutoCloseable> open, File game) throws Exception {
        this.game = game;
        this.base = new File(game, FOLDER + "/openbf2");
        this.open = open;
        this.slices = slices;
        this.installer = new InnoInstaller(setup);
        File list = new File(base, "installed.txt");
        if (list.isFile()) done.addAll(Files.readAllLines(list.toPath(), StandardCharsets.UTF_8));
        boolean mod = false;
        for (InnoInstaller.Entry e : installer.files) {
            String place = place(e);
            if (place == null) continue;
            if (e.path.equalsIgnoreCase(DESC)) mod = true;
            String folder = level(e);
            if (folder == null) {
                coreSize += e.size;
                if (!have(e, place)) coreLeft += e.size;
                continue;
            }
            Level l = levels.get(folder.toLowerCase(Locale.ROOT));
            if (l == null) {
                levels.put(folder.toLowerCase(Locale.ROOT), l = new Level(folder));
                l.installed = true;
            }
            l.size += e.size;
            if (!have(e, place)) l.installed = false;
            String name = e.path.substring(e.path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
            if (name.matches("mapoverview_gpm_coop_\\d+\\.png")) l.bots.add(Integer.parseInt(name.replaceAll("\\D", "")));
        }
        if (!mod) throw new IOException("this installer does not hold Project Reality: BF2 (no mods/pr)");
    }

    /** The maps with bots: the others (four test and sniper maps) could not be played yet. */
    List<Level> levels() {
        List<Level> out = new ArrayList<>();
        for (Level l : levels.values()) if (!l.bots.isEmpty()) out.add(l);
        return out;
    }

    /** What the mod takes without any map, and how much of it is still to be unpacked. */
    long coreSize() { return coreSize; }
    long coreLeft() { return coreLeft; }

    /** setup.exe and setup-N.bin by lower-case name, when the folder has them. */
    private static Map<String, Uri> find(ContentResolver resolver, Uri tree, String id, int depth) {
        Map<String, Uri> files = new TreeMap<>();
        List<String> folders = new ArrayList<>();
        String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE};
        try (Cursor c = resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), columns, null, null, null)) {
            while (c != null && c.moveToNext()) {
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(2))) folders.add(c.getString(0));
                else files.put(String.valueOf(c.getString(1)).toLowerCase(Locale.ROOT),
                        DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)));
            }
        }
        if (files.containsKey("setup.exe") && files.containsKey("setup-1.bin")) return files;
        if (depth == 0) for (String f : folders) {
            Map<String, Uri> found = find(resolver, tree, f, 1);
            if (found != null) return found;
        }
        return null;
    }

    private static InnoInstaller.Data data(ContentResolver resolver, Uri uri, List<AutoCloseable> open) throws IOException {
        ParcelFileDescriptor fd = resolver.openFileDescriptor(uri, "r");
        if (fd == null) throw new IOException("cannot open the installer");
        open.add(fd);
        FileChannel channel = new FileInputStream(fd.getFileDescriptor()).getChannel();
        try {
            channel.position(1).position(0);
        } catch (IOException e) {
            throw new IOException("the installer must be on the phone itself (not in a cloud folder)");
        }
        return (at, b, off, len) -> channel.read(ByteBuffer.wrap(b, off, len), at);
    }

    /** The map folder a file belongs to, or null. */
    private static String level(InnoInstaller.Entry e) {
        if (!e.path.regionMatches(true, 0, LEVELS, 0, LEVELS.length())) return null;
        int end = e.path.indexOf('/', LEVELS.length());
        return end < 0 ? null : e.path.substring(LEVELS.length(), end);
    }

    /** Where a file goes, from the game folder; null for one that is left out. */
    private static String place(InnoInstaller.Entry e) { return place(e.path); }

    /** The same for a path that starts with "{app}/", the folder the mod is installed to on Windows. */
    static String place(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.contains("../") || lower.matches(".*\\.(exe|dll|pyd|bat|so)")) return null;
        if (lower.startsWith(MOD + "bin/")) return null;                  // the Windows launcher and its voice chat
        if (lower.startsWith(MOD)) return FOLDER + "/" + path.substring(MOD.length());
        for (String own : OWN)
            if (lower.startsWith(own)) return FOLDER + "/openbf2/" + path.substring("{app}/".length());
        return null;
    }

    private boolean have(InnoInstaller.Entry e, String place) {
        return done.contains(place) && new File(game, place).length() == e.size;
    }

    /** Unpacks the mod and these maps (lower-case folder names). Goes on after a stop; throws when it cannot. */
    void install(Set<String> maps, ModImport.Progress progress) throws Exception {
        List<InnoInstaller.Entry> work = new ArrayList<>();
        InnoInstaller.Entry desc = null;
        long total = 0;
        Set<String> seen = new HashSet<>();
        for (InnoInstaller.Entry e : installer.files) {
            String place = place(e), level = level(e);
            if (place == null || level != null && !maps.contains(level.toLowerCase(Locale.ROOT))) continue;
            if (!seen.add(place.toLowerCase(Locale.ROOT)) || have(e, place)) continue;
            total += e.size;
            if (e.path.equalsIgnoreCase(DESC)) desc = e;
            else work.add(e);
        }
        long free = free(game);
        if (total + (200L << 20) > free)
            throw new IOException("not enough free storage: " + gb(total) + " are needed, " + gb(free) + " are free");
        if (!base.isDirectory() && !base.mkdirs()) throw new IOException("cannot create " + base);
        final long all = Math.max(total, 1), started = System.currentTimeMillis();
        final AtomicInteger next = new AtomicInteger();
        final AtomicLong unpacked = new AtomicLong(), shown = new AtomicLong();
        final Throwable[] failure = new Throwable[1];
        try (FileOutputStream list = new FileOutputStream(new File(base, "installed.txt"), true)) {
            // two at a time: a large archive takes 64 MB of memory while it is unpacked
            Runnable worker = () -> {
                int i;
                while (!stop && failure[0] == null && (i = next.getAndIncrement()) < work.size()) {
                    InnoInstaller.Entry e = work.get(i);
                    try {
                        unpack(e, list, n -> {
                            if (stop) throw new IOException("stopped");
                            long now = unpacked.addAndGet(n), before = shown.get();
                            if (now - before < (8 << 20) || !shown.compareAndSet(before, now)) return;
                            long seconds = (System.currentTimeMillis() - started) / 1000;
                            String left = seconds < 20 ? "" : ", about " + Math.max(1, (all - now) * seconds / now / 60) + " min left";
                            progress.report("Unpacking Project Reality: " + gb(now) + " of " + gb(all) + left + "\n"
                                    + e.path.substring(e.path.lastIndexOf('/') + 1));
                        });
                    } catch (Throwable t) {
                        synchronized (failure) {
                            if (failure[0] == null) failure[0] = t;
                        }
                    }
                }
            };
            Thread second = new Thread(worker);
            second.start();
            worker.run();
            second.join();
            if (failure[0] == null && !stop && desc != null) unpack(desc, list, n -> { });
        }
        if (stop) throw new IOException("stopped; choose the folder again to go on");
        if (failure[0] instanceof OutOfMemoryError) throw new IOException("the phone has too little free memory for this");
        if (failure[0] != null) throw new IOException(failure[0].getMessage() == null ? failure[0].toString() : failure[0].getMessage());
    }

    private interface Count { void add(int n) throws IOException; }

    private void unpack(InnoInstaller.Entry e, FileOutputStream list, Count counter) throws IOException {
        String place = place(e);
        File file = new File(game, place), part = new File(game, place + ".part");
        File folder = file.getParentFile();
        if (folder != null && !folder.isDirectory() && !folder.mkdirs() && !folder.isDirectory())
            throw new IOException("cannot create " + folder);
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(part), 1 << 18) {
            @Override public synchronized void write(byte[] b, int off, int len) throws IOException {
                for (int n; len > 0; off += n, len -= n) {               // in steps, so the progress moves
                    n = Math.min(len, 1 << 20);
                    super.write(b, off, n);
                    counter.add(n);
                }
            }
        }) {
            installer.extract(e, slices, out);
        } catch (IOException x) {
            part.delete();
            throw new IOException(e.path.substring(e.path.lastIndexOf('/') + 1) + ": " + x.getMessage(), x);
        }
        file.delete();
        if (!part.renameTo(file)) throw new IOException("cannot write " + file);
        synchronized (list) {
            list.write((place + "\n").getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Free storage for the game folder. The folder may not exist yet, and Java then answers 0. */
    static long free(File game) {
        File f = game;
        while (!f.exists() && f.getParentFile() != null) f = f.getParentFile();
        return f.getUsableSpace();
    }

    static String gb(long bytes) {
        return bytes >= 1000000000L ? String.format(Locale.ROOT, "%.1f GB", bytes / 1e9) : bytes / 1000000 + " MB";
    }

    @Override
    public void close() {
        for (AutoCloseable c : open)
            try {
                c.close();
            } catch (Exception ignored) {
            }
        open.clear();
    }
}
