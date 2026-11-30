package io.github.sami16kazah.openbf2;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Bots on every map size. BF2 ships co-op (bots) only at 16 players, conquest at 16/32/64. For each level
 * of the imported copy (mods/*&#47;Levels/*) the 32- and 64-player conquest layouts and their AI strategic
 * areas are added as co-op layers to the level's server.zip (appended in place: the existing data is kept,
 * only the zip directory is rewritten), and the level's Info/*.desc lists them with ai="1", so the
 * multiplayer/LAN co-op host offers every size with bots. Runs once on the player's own copy; the same
 * steps as tools/map_sizes.py on a PC.
 */
final class MapSizes {
    interface Progress { void report(String message); }

    private static final String DONE = ".mapsizes-v1";
    private static final String[] SIZES = {"16", "32", "64"};

    static void apply(File game, Progress progress) throws Exception {
        if (new File(game, DONE).exists()) return;
        File mods = new File(game, "mods");
        File[] modDirs = mods.listFiles();
        if (modDirs != null) for (File mod : modDirs) {
            File[] levels = new File(mod, "Levels").listFiles();
            if (levels == null) continue;
            for (File level : levels) {
                if (!level.isDirectory()) continue;
                progress.report("Adding bots to every map size...\n" + mod.getName() + " / " + level.getName());
                try {
                    level(level);
                } catch (Exception e) {
                    // one broken level must not stop the others
                }
            }
        }
        new FileOutputStream(new File(game, DONE)).close();
    }

    private static void level(File level) throws Exception {
        File server = new File(level, "server.zip");
        if (!server.isFile()) return;
        Map<String, String> names = new LinkedHashMap<>(); // lower-case -> stored name
        try (ZipFile z = new ZipFile(server)) {
            for (java.util.Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements();) {
                String n = e.nextElement().getName();
                names.put(n.toLowerCase(Locale.ROOT), n);
            }
        }
        Map<String, byte[]> add = new LinkedHashMap<>();
        List<String> sizes = new ArrayList<>();
        try (ZipFile z = new ZipFile(server)) {
            for (String size : SIZES) {
                String cqObjects = names.get("gamemodes/gpm_cq/" + size + "/gameplayobjects.con");
                String cqAreas = names.get("gamemodes/gpm_cq/" + size + "/ai/strategicareas.ai");
                if (cqObjects == null || cqAreas == null) continue; // no conquest layout or no AI areas
                sizes.add(size);
                if (names.containsKey("gamemodes/gpm_coop/" + size + "/gameplayobjects.con")) continue;
                add.put(coopName(cqObjects), read(z, cqObjects));
                add.put(coopName(cqAreas), read(z, cqAreas));
            }
        }
        if (!add.isEmpty()) {
            File tmp = new File(level, "server.zip.tmp");
            copy(server, tmp);
            ZipAppend.append(tmp, add);
            if (!tmp.renameTo(server)) throw new Exception("cannot replace " + server);
        }
        if (!sizes.isEmpty()) desc(level, sizes);
    }

    /** GameModes/gpm_cq/32/... -> GameModes/gpm_coop/32/... keeping the archive's spelling. */
    private static String coopName(String cq) {
        int at = cq.toLowerCase(Locale.ROOT).indexOf("gpm_cq/");
        return cq.substring(0, at) + "gpm_coop/" + cq.substring(at + "gpm_cq/".length());
    }

    private static final Pattern MAPTYPE = Pattern.compile("<maptype([^>]*)>(.*?)</maptype>", Pattern.DOTALL);

    /** Info/<level>.desc: co-op maptype entries (ai="1") for every size conquest has AI areas for. */
    private static void desc(File level, List<String> sizes) throws Exception {
        File info = new File(level, "Info");
        File[] descs = info.listFiles((d, n) -> n.toLowerCase(Locale.ROOT).endsWith(".desc"));
        if (descs == null || descs.length == 0) return;
        File f = descs[0];
        String text = new String(readAll(new FileInputStream(f)), StandardCharsets.ISO_8859_1);
        String cq = modeBlock(text, "gpm_cq");
        if (cq == null) return;
        String coop = modeBlock(text, "gpm_coop");
        StringBuilder entries = new StringBuilder();
        for (String size : sizes) {
            if (coop != null && Pattern.compile("players=\"" + size + "\"").matcher(coop).find()) continue;
            Matcher m = MAPTYPE.matcher(cq);
            String attrs = null, body = null;
            while (m.find()) if (m.group(1).contains("players=\"" + size + "\"")) { attrs = m.group(1); body = m.group(2); break; }
            if (attrs == null) continue;
            attrs = attrs.replaceAll("\\s*ai=\"[^\"]*\"", "");
            entries.append("\t\t\t<maptype ai=\"1\"").append(attrs).append('>').append(body).append("</maptype>\n");
            // the menu's map picture for the size
            File png = new File(info, "gpm_cq_" + size + "_menuMap.png"), coopPng = new File(info, "gpm_coop_" + size + "_menuMap.png");
            if (png.isFile() && !coopPng.exists()) copy(png, coopPng);
        }
        if (entries.length() == 0) return;
        String updated;
        if (coop != null) {
            int end = text.indexOf("</mode>", text.indexOf(coop) + 1);
            updated = text.substring(0, end) + entries + "\t\t" + text.substring(end);
        } else {
            int end = text.indexOf("</modes>");
            if (end < 0) return;
            updated = text.substring(0, end) + "\t\t<mode type=\"gpm_coop\">\n" + entries + "\t\t</mode>\n\t" + text.substring(end);
        }
        try (OutputStream out = new FileOutputStream(f)) { out.write(updated.getBytes(StandardCharsets.ISO_8859_1)); }
    }

    private static String modeBlock(String text, String mode) {
        Matcher m = Pattern.compile("<mode\\s+type=\"" + mode + "\"\\s*>.*?</mode>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(text);
        return m.find() ? m.group() : null;
    }

    private static byte[] read(ZipFile z, String name) throws Exception {
        try (InputStream in = z.getInputStream(z.getEntry(name))) { return readAll(in); }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        try (InputStream s = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = s.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private static void copy(File from, File to) throws Exception {
        try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[1 << 20];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    /** Adds stored (uncompressed) entries to an existing zip: new local entries replace the old directory,
     *  which is written again after them with the new entries' records and a new end record. */
    static final class ZipAppend {
        static void append(File zip, Map<String, byte[]> entries) throws Exception {
            try (RandomAccessFile f = new RandomAccessFile(zip, "rw")) {
                long len = f.length();
                int tail = (int) Math.min(len, 65557);
                byte[] end = new byte[tail];
                f.seek(len - tail);
                f.readFully(end);
                int eocd = -1;
                for (int i = tail - 22; i >= 0; i--)
                    if (u32(end, i) == 0x06054b50L) { eocd = i; break; }
                if (eocd < 0) throw new Exception("no zip end record in " + zip);
                int count = u16(end, eocd + 10);
                long cdSize = u32(end, eocd + 12), cdOffset = u32(end, eocd + 16);
                byte[] directory = new byte[(int) cdSize];
                f.seek(cdOffset);
                f.readFully(directory);
                f.setLength(cdOffset);
                f.seek(cdOffset);
                ByteArrayOutputStream central = new ByteArrayOutputStream();
                central.write(directory);
                long offset = cdOffset;
                for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                    byte[] name = e.getKey().getBytes(StandardCharsets.UTF_8), data = e.getValue();
                    CRC32 crc = new CRC32();
                    crc.update(data);
                    ByteArrayOutputStream local = new ByteArrayOutputStream();
                    w32(local, 0x04034b50L); w16(local, 20); w16(local, 0); w16(local, 0); w16(local, 0); w16(local, 0x21);
                    w32(local, crc.getValue()); w32(local, data.length); w32(local, data.length);
                    w16(local, name.length); w16(local, 0); local.write(name); local.write(data);
                    f.write(local.toByteArray());
                    w32(central, 0x02014b50L); w16(central, 20); w16(central, 20); w16(central, 0); w16(central, 0);
                    w16(central, 0); w16(central, 0x21); w32(central, crc.getValue()); w32(central, data.length);
                    w32(central, data.length); w16(central, name.length); w16(central, 0); w16(central, 0);
                    w16(central, 0); w16(central, 0); w32(central, 0); w32(central, offset); central.write(name);
                    offset += local.size();
                }
                byte[] cd = central.toByteArray();
                ByteArrayOutputStream eo = new ByteArrayOutputStream();
                w32(eo, 0x06054b50L); w16(eo, 0); w16(eo, 0); w16(eo, count + entries.size()); w16(eo, count + entries.size());
                w32(eo, cd.length); w32(eo, offset); w16(eo, 0);
                f.write(cd);
                f.write(eo.toByteArray());
            }
        }
        private static int u16(byte[] b, int i) { return (b[i] & 255) | (b[i + 1] & 255) << 8; }
        private static long u32(byte[] b, int i) { return (u16(b, i) | (long) u16(b, i + 2) << 16) & 0xffffffffL; }
        private static void w16(ByteArrayOutputStream o, int v) { o.write(v & 255); o.write((v >> 8) & 255); }
        private static void w32(ByteArrayOutputStream o, long v) { w16(o, (int) (v & 0xffff)); w16(o, (int) ((v >> 16) & 0xffff)); }
    }

    private MapSizes() {}
}
