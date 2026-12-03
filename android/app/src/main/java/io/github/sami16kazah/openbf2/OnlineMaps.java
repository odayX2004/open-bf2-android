package io.github.sami16kazah.openbf2;

import android.content.ContentResolver;
import android.net.Uri;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The original (retail) server.zip of each map, for joining internet servers. Public servers that check content
 * compare a player's map archives (client.zip and server.zip) with DICE's fingerprints; the bot layers this app
 * adds (MapSizes) and community map packs change server.zip, so such servers refused the phone ("modified
 * content") and others sent objects that did not match it (a crash). The engine mounts <map>/server_retail.zip
 * in place of server.zip when it joins another game's server and both give the same layer (GameLogic.cpp,
 * chooseServerArchive); games the phone hosts keep server.zip with its bot layers.
 * <p>
 * The files come in one zip made on a PC by tools/retail_levels.py from the free Battlefield 2 1.50 dedicated
 * server: entries &lt;mod&gt;/&lt;map&gt;/server.zip. Each goes to mods/&lt;mod&gt;/Levels/&lt;map&gt;/server_retail.zip
 * (folder names in any case) once its copy is complete; maps the phone does not have are skipped.
 */
final class OnlineMaps {
    interface Progress { void report(String message); }

    static final String RETAIL = "server_retail.zip";
    private static final Pattern ENTRY = Pattern.compile("(?:.*/)?([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)/server\\.zip",
            Pattern.CASE_INSENSITIVE);

    private OnlineMaps() {}

    /** Installs the zip's map files; the sentence the launcher shows. */
    static String importZip(ContentResolver resolver, Uri file, File game, Progress progress) throws Exception {
        int installed = 0, missing = 0;
        try (InputStream raw = resolver.openInputStream(file)) {
            if (raw == null) throw new Exception("cannot open the file");
            ZipInputStream zip = new ZipInputStream(new BufferedInputStream(raw, 1 << 16));
            ZipEntry e;
            byte[] buf = new byte[1 << 16];
            while ((e = zip.getNextEntry()) != null) {
                Matcher m = ENTRY.matcher(e.getName().replace('\\', '/'));
                if (e.isDirectory() || !m.matches()) continue;
                File level = levelDir(game, m.group(1), m.group(2));
                if (level == null) { missing++; continue; }
                progress.report("Adding the online files of " + level.getName() + "...");
                File tmp = new File(level, RETAIL + ".tmp");
                long written = 0;
                try (OutputStream out = new FileOutputStream(tmp)) {
                    int n;
                    while ((n = zip.read(buf)) > 0) { out.write(buf, 0, n); written += n; }
                }
                if (e.getSize() >= 0 && written != e.getSize()) {
                    tmp.delete();
                    throw new Exception("the file is cut short at " + level.getName() + "; copy it to the phone again");
                }
                File target = new File(level, RETAIL);
                target.delete();
                if (!tmp.renameTo(target)) throw new Exception("cannot write " + target);
                installed++;
            }
        }
        if (installed == 0) return "No map files found (the zip that tools/retail_levels.py makes: <mod>/<map>/server.zip).";
        return "Online map files added for " + installed + " maps" + (missing > 0 ? " (" + missing + " maps not on this phone)" : "")
                + ". Joining internet servers now uses them.";
    }

    /** How many maps of the installed mods have their online file. */
    static int count(File game) {
        int n = 0;
        File[] mods = new File(game, "mods").listFiles();
        if (mods != null) for (File mod : mods) {
            File levels = child(mod, "Levels");
            File[] maps = levels != null ? levels.listFiles() : null;
            if (maps != null) for (File map : maps) if (new File(map, RETAIL).isFile()) n++;
        }
        return n;
    }

    private static File levelDir(File game, String mod, String map) {
        File m = child(new File(game, "mods"), mod);
        File levels = m != null ? child(m, "Levels") : null;
        return levels != null ? child(levels, map) : null;
    }

    private static File child(File dir, String name) {
        File[] kids = dir.listFiles();
        if (kids != null) for (File k : kids)
            if (k.isDirectory() && k.getName().toLowerCase(Locale.ROOT).equals(name.toLowerCase(Locale.ROOT))) return k;
        return null;
    }
}
