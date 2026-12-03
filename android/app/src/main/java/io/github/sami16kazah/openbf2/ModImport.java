package io.github.sami16kazah.openbf2;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Adds mods to the game folder's mods/: from a picked folder (a mod, a folder of mods, an unpacked installer)
 * or from a .zip or a self-extracting .exe that is a zip (WinZip and 7-Zip SFX installers: the zip after the
 * program at the front). A mod is a folder holding a mod.desc; the folders a mod mounts archives from
 * ("mods/<name>/..." in its ClientArchives.con / ServerArchives.con, e.g. Desert Conflict Xtended's dcon) are
 * added with it when the picked folder or archive has them. Each mod replaces an older copy only once its
 * own copy is complete; Battlefield 2 (bf2) and Special Forces (xpack) are never replaced. Windows programs
 * (.exe, .dll) are left out.
 */
final class ModImport {
    interface Progress { void report(String text); }

    private static final Pattern MOUNT = Pattern.compile("(?i)mods/([A-Za-z0-9_.-]+)/");
    private static final int MAX_DEPTH = 3;

    private final ContentResolver resolver;
    private final File game;
    private final Progress progress;
    final List<String> added = new ArrayList<>(), missing = new ArrayList<>(), skipped = new ArrayList<>();
    private long copied;

    ModImport(ContentResolver resolver, File game, Progress progress) {
        this.resolver = resolver;
        this.game = game;
        this.progress = progress;
    }

    /** The sentence the launcher shows when the import ended. */
    String summary() {
        StringBuilder b = new StringBuilder();
        if (added.isEmpty()) b.append("No mod found (a mod is a folder with a mod.desc).");
        else b.append("Added ").append(String.join(", ", added)).append(".");
        if (!missing.isEmpty())
            b.append(" Missing: ").append(String.join(", ", missing))
                    .append(" (folders the mod loads archives from; add them too, from the folder that holds them).");
        if (!skipped.isEmpty()) b.append(" Not replaced: ").append(String.join(", ", skipped)).append(" (the base game).");
        return b.toString();
    }

    // ---- a picked folder --------------------------------------------------------------------------------

    void fromFolder(Uri tree) throws Exception {
        String rootId = DocumentsContract.getTreeDocumentId(tree);
        // every folder to MAX_DEPTH below the picked one; the walk does not enter a mod
        List<String[]> dirs = new ArrayList<>();               // {docId, name}
        List<String[]> mods = new ArrayList<>();
        walk(tree, rootId, nameOf(rootId), 0, dirs, mods);
        Map<String, String[]> imports = new LinkedHashMap<>(); // lower-case name -> {docId, name}
        for (String[] m : mods) imports.put(m[1].toLowerCase(Locale.ROOT), m);
        for (String[] m : mods) {
            String lists = childText(tree, m[0], "clientarchives.con") + "\n" + childText(tree, m[0], "serverarchives.con");
            for (String dep : mounts(lists, m[1])) {
                if (imports.containsKey(dep) || inMods(dep) != null) continue;
                String[] found = null;
                for (String[] d : dirs) if (d[1].equalsIgnoreCase(dep)) { found = d; break; }
                if (found != null) imports.put(dep, found);
                else if (!missing.contains(dep)) missing.add(dep);
            }
        }
        File work = new File(game, ".adding");
        for (String[] m : imports.values()) {
            if (isBaseGame(m[1])) { skipped.add(m[1]); continue; }
            deleteTree(work);
            progress.report("Adding " + m[1] + "...");
            copyTree(tree, m[0], work, m[1]);
            place(work, m[1]);
            added.add(m[1]);
        }
    }

    private void walk(Uri tree, String id, String name, int depth, List<String[]> dirs, List<String[]> mods) {
        dirs.add(new String[] {id, name});
        String[][] kids = list(tree, id);
        for (String[] k : kids)
            if (!isDir(k) && k[1].equalsIgnoreCase("mod.desc")) {
                mods.add(new String[] {id, name});
                return;
            }
        if (depth >= MAX_DEPTH) return;
        for (String[] k : kids) if (isDir(k)) walk(tree, k[0], k[1], depth + 1, dirs, mods);
    }

    private String childText(Uri tree, String dirId, String fileName) {
        for (String[] k : list(tree, dirId))
            if (!isDir(k) && k[1].equalsIgnoreCase(fileName)) {
                try (InputStream in = resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, k[0]))) {
                    return readSmall(in);
                } catch (Exception e) {
                    return "";
                }
            }
        return "";
    }

    private void copyTree(Uri tree, String docId, File dest, String mod) throws Exception {
        if (!dest.isDirectory() && !dest.mkdirs()) throw new Exception("cannot create " + dest);
        for (String[] k : list(tree, docId)) {
            File out = new File(dest, k[1]);
            if (isDir(k)) copyTree(tree, k[0], out, mod);
            else if (!windowsProgram(k[1])) {
                try (InputStream in = resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, k[0]));
                     OutputStream os = new FileOutputStream(out)) {
                    copyStream(in, os, "Adding " + mod, k[1]);
                }
            }
        }
    }

    private String[][] list(Uri tree, String docId) {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        String[] cols = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE};
        try (Cursor c = resolver.query(children, cols, null, null, null)) {
            if (c == null) return new String[0][];
            String[][] out = new String[c.getCount()][];
            int i = 0;
            while (c.moveToNext()) out[i++] = new String[] {c.getString(0), c.getString(1), c.getString(2)};
            return out;
        }
    }

    private static boolean isDir(String[] k) { return DocumentsContract.Document.MIME_TYPE_DIR.equals(k[2]); }

    private static String nameOf(String docId) {
        return docId.substring(Math.max(docId.lastIndexOf('/'), docId.lastIndexOf(':')) + 1);
    }

    // ---- a .zip or a self-extracting .exe ------------------------------------------------------------------

    /** archiveName: the file's name, for a mod whose files sit at the top of the archive (no folder). */
    void fromArchive(Uri file, String archiveName) throws Exception {
        File staging = new File(game, ".adding-mods");
        deleteTree(staging);
        if (!staging.mkdirs()) throw new Exception("cannot create " + staging);
        try {
            try (InputStream raw = resolver.openInputStream(file)) {
                if (raw == null) throw new Exception("cannot open the file");
                BufferedInputStream in = new BufferedInputStream(raw, 1 << 16);
                if (!skipToZip(in))
                    throw new Exception("this file holds no zip archive. An installer that has to run on Windows "
                            + "(not a zip inside): install or unpack it on a PC, then add the mod's folder");
                // names not marked UTF-8 are read byte for byte (Latin-1), so an old archive never stops here
                ZipInputStream zip = new ZipInputStream(new SequenceInputStream(
                        new ByteArrayInputStream(new byte[] {'P', 'K', 3, 4}), in), StandardCharsets.ISO_8859_1);
                String root = staging.getCanonicalPath() + File.separator;
                ZipEntry e;
                while ((e = zip.getNextEntry()) != null) {
                    String name = e.getName().replace('\\', '/');
                    File out = new File(staging, name);
                    if (!out.getCanonicalPath().startsWith(root)) continue;              // outside: never written
                    if (e.isDirectory()) {
                        out.mkdirs();
                        continue;
                    }
                    if (windowsProgram(name)) continue;
                    File parent = out.getParentFile();
                    if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new Exception("cannot create " + parent);
                    try (OutputStream os = new FileOutputStream(out)) {
                        copyStream(zip, os, "Unpacking", name);
                    }
                }
            }
            List<File> dirs = new ArrayList<>(), mods = new ArrayList<>();
            if (child(staging, "mod.desc") != null) {
                // the mod's files at the top of the archive: the mod is named after the archive
                String base = archiveName.replaceAll("\\.[A-Za-z0-9]+$", "").replaceAll("[^A-Za-z0-9_.-]", "_");
                File named = new File(staging.getParentFile(), ".adding-mods-" + base);
                deleteTree(named);
                if (!staging.renameTo(named)) throw new Exception("cannot rename " + staging);
                File holder = new File(game, ".adding-mods");
                holder.mkdirs();
                File inside = new File(holder, base.isEmpty() ? "mod" : base);
                if (!named.renameTo(inside)) throw new Exception("cannot move " + named);
            }
            walk(staging, 0, dirs, mods);
            Map<String, File> imports = new LinkedHashMap<>();
            for (File m : mods) imports.put(m.getName().toLowerCase(Locale.ROOT), m);
            for (File m : mods) {
                String lists = fileText(child(m, "clientarchives.con")) + "\n" + fileText(child(m, "serverarchives.con"));
                for (String dep : mounts(lists, m.getName())) {
                    if (imports.containsKey(dep) || inMods(dep) != null) continue;
                    File found = null;
                    for (File d : dirs) if (d.getName().equalsIgnoreCase(dep)) { found = d; break; }
                    if (found != null) imports.put(dep, found);
                    else if (!missing.contains(dep)) missing.add(dep);
                }
            }
            for (File m : imports.values()) {
                if (isBaseGame(m.getName())) { skipped.add(m.getName()); continue; }
                progress.report("Adding " + m.getName() + "...");
                place(m, m.getName());
                added.add(m.getName());
            }
        } finally {
            deleteTree(staging);
        }
    }

    /**
     * Reads up to the first zip entry ("PK\3\4"), past an installer program at the front (at most 256 MB).
     * The signature counts only when a plausible entry header follows it, since the program's own bytes can
     * hold it too.
     */
    private static boolean skipToZip(BufferedInputStream in) throws Exception {
        final byte[] sig = {'P', 'K', 3, 4};
        int matched = 0;
        long limit = 256L << 20;
        for (long read = 0; read < limit; read++) {
            int b = in.read();
            if (b < 0) return false;
            if (b == (sig[matched] & 0xff)) {
                if (++matched < 4) continue;
                matched = 0;
                in.mark(32);
                byte[] h = new byte[26];
                int got = 0, n;
                while (got < h.length && (n = in.read(h, got, h.length - got)) > 0) got += n;
                in.reset();
                if (got == h.length && entryHeader(h)) return true;
            } else {
                matched = b == 'P' ? 1 : 0;
            }
        }
        return false;
    }

    /** A local entry header's fields after the signature: a known version, method and name length. */
    private static boolean entryHeader(byte[] h) {
        int version = (h[0] & 0xff) | (h[1] & 0xff) << 8;
        int method = (h[4] & 0xff) | (h[5] & 0xff) << 8;
        int nameLength = (h[22] & 0xff) | (h[23] & 0xff) << 8;
        return version <= 63 && (method == 0 || method == 8 || method == 9 || method == 12 || method == 14)
                && nameLength > 0 && nameLength <= 1024;
    }

    private static void walk(File dir, int depth, List<File> dirs, List<File> mods) {
        dirs.add(dir);
        if (child(dir, "mod.desc") != null && depth > 0) {
            mods.add(dir);
            return;
        }
        if (depth >= MAX_DEPTH + 1) return;                     // the staging folder is one level above
        File[] kids = dir.listFiles();
        if (kids != null) for (File k : kids) if (k.isDirectory()) walk(k, depth + 1, dirs, mods);
    }

    // ---- shared ------------------------------------------------------------------------------------------

    /** The mod folders an archive list mounts from, other than the mod itself, lower case. */
    private static List<String> mounts(String lists, String self) {
        List<String> out = new ArrayList<>();
        Matcher m = MOUNT.matcher(lists);
        while (m.find()) {
            String name = m.group(1).toLowerCase(Locale.ROOT);
            if (!name.equalsIgnoreCase(self) && !out.contains(name)) out.add(name);
        }
        return out;
    }

    private File inMods(String name) {
        File[] mods = new File(game, "mods").listFiles();
        if (mods != null) for (File m : mods) if (m.isDirectory() && m.getName().equalsIgnoreCase(name)) return m;
        return null;
    }

    private static boolean isBaseGame(String name) {
        return name.equalsIgnoreCase("bf2") || name.equalsIgnoreCase("xpack");
    }

    /** Puts a finished copy in place as mods/<name>, the older copy (any case) moved away only then. */
    private void place(File copy, String name) throws Exception {
        File mods = new File(game, "mods");
        if (!mods.isDirectory() && !mods.mkdirs()) throw new Exception("cannot create " + mods);
        File old = new File(game, ".replaced");
        deleteTree(old);
        File existing = inMods(name);
        if (existing != null && !existing.renameTo(old)) throw new Exception("cannot move the old " + existing);
        File dest = new File(mods, name);
        if (!copy.renameTo(dest)) {
            if (existing != null) old.renameTo(existing);
            throw new Exception("cannot move the copy to " + dest);
        }
        deleteTree(old);
    }

    private void copyStream(InputStream in, OutputStream os, String what, String file) throws Exception {
        byte[] buf = new byte[1 << 20];
        int n;
        while ((n = in.read(buf)) > 0) {
            os.write(buf, 0, n);
            long before = copied;
            copied += n;
            if ((copied >> 23) != (before >> 23)) progress.report(what + ": " + (copied >> 20) + " MB\n" + file);
        }
    }

    private static boolean windowsProgram(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".exe") || lower.endsWith(".dll");
    }

    private static File child(File dir, String name) {
        File[] kids = dir.listFiles();
        if (kids != null) for (File k : kids) if (k.isFile() && k.getName().equalsIgnoreCase(name)) return k;
        return null;
    }

    private static String fileText(File f) {
        if (f == null) return "";
        try (InputStream in = new FileInputStream(f)) {
            return readSmall(in);
        } catch (Exception e) {
            return "";
        }
    }

    private static String readSmall(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0 && out.size() < (1 << 20)) out.write(buf, 0, n);
        return new String(out.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
