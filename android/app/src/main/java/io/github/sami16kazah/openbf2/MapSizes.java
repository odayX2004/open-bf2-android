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
 * Bots on every map size. BF2 ships bot layers (co-op, singleplayer sp1) only at 16 players, conquest at
 * 16/32/64. For each level of the imported copy (mods/*&#47;Levels/*) every conquest size is copied to co-op
 * (gpm_coop/size: multiplayer and LAN games with bots) and to singleplayer sp2 (32 players) / sp3 (64) - the
 * engine picks sp1/sp2/sp3 by player count. Conquest 32/64 ship empty AI strategic areas: they are generated
 * from the layout's control points (see {@link #strategicAreas}). The layers are appended to the level's
 * server.zip in place (existing data kept, only the zip directory rewritten) and the level's Info/*.desc
 * lists them with ai="1". Idempotent; the same steps as tools/map_sizes.py on a PC.
 */
final class MapSizes {
    interface Progress { void report(String message); }

    private static final String DONE = ".mapsizes-v6";
    private static final String[] SIZES = {"16", "32", "64"};

    /** The modes a conquest layout of this size is copied to. */
    private static String[] targets(String size) {
        if (size.equals("32")) return new String[] {"gpm_coop", "sp2"};
        if (size.equals("64")) return new String[] {"gpm_coop", "sp3"};
        return new String[] {"gpm_coop"};
    }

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
        // bots need the level's navigation data (AIPathFinding/ or GTSData/); without it they cannot move
        boolean navigation = false;
        for (String n : names.keySet()) navigation |= n.startsWith("aipathfinding/") || n.startsWith("gtsdata/");
        if (!navigation) return;
        Map<String, byte[]> add = new LinkedHashMap<>();
        List<String> sizes = new ArrayList<>();
        try (ZipFile z = new ZipFile(server)) {
            for (String size : SIZES) {
                String cqObjects = names.get("gamemodes/gpm_cq/" + size + "/gameplayobjects.con");
                if (cqObjects == null) continue; // no conquest layout of this size
                String cqAreas = names.get("gamemodes/gpm_cq/" + size + "/ai/strategicareas.ai");
                byte[] objects = read(z, cqObjects), areas = cqAreas != null ? read(z, cqAreas) : new byte[0];
                if (cqAreas == null)   // a layout without an AI file: a new one beside its objects
                    cqAreas = cqObjects.substring(0, cqObjects.length() - "GamePlayObjects.con".length()) + "AI/StrategicAreas.ai";
                if (!hasAreas(areas)) {
                    areas = strategicAreas(objects);           // conquest 32/64 ship empty areas
                    if (areas == null) continue;
                }
                sizes.add(size);
                for (String mode : targets(size)) {
                    String objectsName = modeName(cqObjects, mode), areasName = modeName(cqAreas, mode);
                    // never a second entry of the same name (the zip readers would see the first)
                    if (!names.containsKey(objectsName.toLowerCase(Locale.ROOT))) add.put(objectsName, objects);
                    if (!names.containsKey(areasName.toLowerCase(Locale.ROOT))) add.put(areasName, areas);
                }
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

    private static boolean hasAreas(byte[] areas) {
        return new String(areas, StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT).contains("createfromcontrolpoint");
    }

    private static final Pattern CP_TEMPLATE = Pattern.compile("ObjectTemplate\\.create\\s+ControlPoint\\s+(\\S+)");
    private static final Pattern PLACED = Pattern.compile("Object\\.create\\s+(\\S+)\\s*\\n(.*?)(?=\\n\\s*\\n|\\n\\s*rem|\\z)", Pattern.DOTALL);
    private static final Pattern POSITION = Pattern.compile("Object\\.absolutePosition\\s+(\\S+)/(\\S+)/(\\S+)");
    private static final Pattern LAYER = Pattern.compile("Object\\.layer\\s+(\\d+)");

    /** AI strategic areas for a layout that ships none: one per control point, on the point's layer, linked
     *  to its neighbours (a spanning tree, so every area is reachable, plus each point's two nearest). */
    static byte[] strategicAreas(byte[] objects) {
        String text = new String(objects, StandardCharsets.ISO_8859_1).replace("\r", "");
        java.util.Set<String> templates = new java.util.HashSet<>();
        Matcher t = CP_TEMPLATE.matcher(text);
        while (t.find()) templates.add(t.group(1).toLowerCase(Locale.ROOT));
        List<String> names = new ArrayList<>(), layers = new ArrayList<>();
        List<double[]> at = new ArrayList<>();
        Matcher m = PLACED.matcher(text);
        while (m.find()) {
            if (!templates.contains(m.group(1).toLowerCase(Locale.ROOT))) continue;
            Matcher p = POSITION.matcher(m.group(2));
            if (!p.find()) continue;
            Matcher l = LAYER.matcher(m.group(2));
            names.add(m.group(1));
            layers.add(l.find() ? l.group(1) : "1");
            at.add(new double[] {Double.parseDouble(p.group(1)), Double.parseDouble(p.group(2)), Double.parseDouble(p.group(3))});
        }
        int n = names.size();
        if (n < 2) return null;
        java.util.List<java.util.TreeSet<String>> links = new ArrayList<>();
        for (int i = 0; i < n; i++) links.add(new java.util.TreeSet<>());
        boolean[] inside = new boolean[n];
        inside[0] = true;
        for (int added = 1; added < n; added++) {              // Prim's spanning tree
            int bi = -1, bj = -1; double best = Double.MAX_VALUE;
            for (int i = 0; i < n; i++) if (inside[i]) for (int j = 0; j < n; j++) if (!inside[j]) {
                double d = dist(at.get(i), at.get(j));
                if (d < best) { best = d; bi = i; bj = j; }
            }
            inside[bj] = true;
            links.get(bi).add(names.get(bj)); links.get(bj).add(names.get(bi));
        }
        for (int i = 0; i < n; i++) {                           // and the two nearest, both ways
            Integer[] order = new Integer[n];
            for (int j = 0; j < n; j++) order[j] = j;
            final int from = i;
            java.util.Arrays.sort(order, (a, b) -> Double.compare(dist(at.get(from), at.get(a)), dist(at.get(from), at.get(b))));
            int taken = 0;
            for (Integer j : order) {
                if (j == i) continue;
                links.get(i).add(names.get(j)); links.get(j).add(names.get(i));
                if (++taken == 2) break;
            }
        }
        StringBuilder out = new StringBuilder("rem *** Create strategic areas ***\r\nrem generated from the control points (OpenBF2 Android port)\r\n");
        for (int i = 0; i < n; i++)
            out.append("aiStrategicArea.createFromControlPoint ").append(names.get(i)).append(' ').append(601 + i)
               .append(" 50\r\naiStrategicArea.layer ").append(layers.get(i)).append("\r\n\r\n");
        for (int i = 0; i < n; i++) {
            double[] p = at.get(i);
            String pos = fmt(p[0]) + "/" + fmt(p[1]) + "/" + fmt(p[2]);
            out.append("aiStrategicArea.setActive ").append(names.get(i)).append("\r\n");
            for (String nb : links.get(i)) out.append("AIStrategicArea.addNeighbour ").append(nb).append("\r\n");
            out.append("aiStrategicArea.addObjectTypeFlag ControlPoint\r\n")
               .append("AIStrategicArea.setOrderPosition Infantry ").append(pos).append("\r\n")
               .append("AIStrategicArea.setOrderPosition Vehicle ").append(pos).append("\r\n")
               .append("aiStrategicArea.setSide 0\r\naiStrategicArea.vehicleSearchRadius 10\r\n\r\n");
        }
        return out.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    private static double dist(double[] a, double[] b) {
        double dx = a[0] - b[0], dz = a[2] - b[2];
        return Math.sqrt(dx * dx + dz * dz);
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.3f", v);
    }

    /** GameModes/gpm_cq/32/... -> GameModes/<mode>/32/... keeping the archive's spelling. */
    private static String modeName(String cq, String mode) {
        int at = cq.toLowerCase(Locale.ROOT).indexOf("gpm_cq/");
        return cq.substring(0, at) + mode + "/" + cq.substring(at + "gpm_cq/".length());
    }

    private static final Pattern MAPTYPE = Pattern.compile("<maptype([^>]*)>(.*?)</maptype>", Pattern.DOTALL);

    /** Info/<level>.desc: maptype entries (ai="1") of every bot mode for every size conquest has AI areas for. */
    private static void desc(File level, List<String> sizes) throws Exception {
        File info = new File(level, "Info");
        File[] descs = info.listFiles((d, n) -> n.toLowerCase(Locale.ROOT).endsWith(".desc"));
        if (descs == null || descs.length == 0) return;
        File f = descs[0];
        String text = new String(readAll(new FileInputStream(f)), StandardCharsets.ISO_8859_1);
        String cq = modeBlock(text, "gpm_cq");
        if (cq == null) return;
        boolean changed = false;
        // ai="1" on conquest's sizes too: the Singleplayer screen lists those (16 only, as shipped), and
        // its 32/64 picks are played as sp2/sp3
        String flagged = cq;
        for (String size : sizes) {
            // the Singleplayer screen's picture for a size: Info/sp1_<size>_menuMap.png
            File png = new File(info, "gpm_cq_" + size + "_menuMap.png"), spPng = new File(info, "sp1_" + size + "_menuMap.png");
            if (png.isFile() && !spPng.exists()) copy(png, spPng);
        }
        for (String size : sizes)
            flagged = flagged.replaceAll("<maptype(?![^>]*\\bai=)([^>]*players=\"" + size + "\")", "<maptype ai=\"1\"$1");
        if (!flagged.equals(cq)) {
            text = text.replace(cq, flagged);
            cq = flagged;
            changed = true;
        }
        for (String mode : new String[] {"gpm_coop", "sp2", "sp3"}) {
            String block = modeBlock(text, mode);
            StringBuilder entries = new StringBuilder();
            for (String size : sizes) {
                boolean wanted = false;
                for (String t : targets(size)) wanted |= t.equals(mode);
                if (!wanted || (block != null && block.contains("players=\"" + size + "\""))) continue;
                Matcher m = MAPTYPE.matcher(cq);
                while (m.find()) {
                    if (!m.group(1).contains("players=\"" + size + "\"")) continue;
                    String attrs = m.group(1).replaceAll("\\s*ai=\"[^\"]*\"", "");
                    entries.append("\t\t\t<maptype ai=\"1\"").append(attrs).append('>').append(m.group(2)).append("</maptype>\n");
                    File png = new File(info, "gpm_cq_" + size + "_menuMap.png"), copy = new File(info, mode + "_" + size + "_menuMap.png");
                    if (png.isFile() && !copy.exists()) copy(png, copy);
                    break;
                }
            }
            if (entries.length() == 0) continue;
            if (block != null) {
                int end = text.indexOf("</mode>", text.indexOf(block) + 1);
                text = text.substring(0, end) + entries + "\t\t" + text.substring(end);
            } else {
                int end = text.indexOf("</modes>");
                if (end < 0) continue;
                text = text.substring(0, end) + "\t\t<mode type=\"" + mode + "\">\n" + entries + "\t\t</mode>\n\t" + text.substring(end);
            }
            changed = true;
        }
        if (changed) try (OutputStream out = new FileOutputStream(f)) { out.write(text.getBytes(StandardCharsets.ISO_8859_1)); }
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
