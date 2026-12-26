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
 * <p>
 * v7: the generated areas name each control point by its own id (ObjectTemplate.controlPointId). Up to v6
 * they were numbered 601, 602, ...: the engine drops an area whose control point does not exist, so every
 * generated 32/64 layer (and the few generated co-op 16 ones) had no areas and its bots never spawned. A v7
 * pass replaces what an earlier version generated (the areas files carry {@link #GENERATED}) and the empty
 * layouts some levels ship for sizes they never had (Dragon Valley, Highway Tampa: no control points).
 * <p>
 * v9: bots could not move at 32/64 players. The shipped navigation data (AIPathFinding) covers only the
 * 16-player area, and the 32/64 conquest layouts reach far outside it. 32/64-player bot layers (singleplayer
 * and co-op) now copy the level's 16-player bot layout with DICE's own areas, so more bots play the area they
 * can move in (the community "64 SP" packs do the same). Generated areas remain only for levels without a
 * usable 16-player bot layout; they all go on layer 1, because the engine links neighbours only within one
 * layer (AIStrategicObjectManager::addNeighbour).
 * v10: a 32/64 bot layer that came with the level or an addon (community 64-player co-op maps bring their own
 * navigation data for the whole map) is never replaced, and singleplayer at that size copies it.
 * v11: the desc edited is Info/&lt;level&gt;.desc (FuShe Pass and Dalian Plant ship a second, &lt;level&gt;_AI.desc,
 * and v10 could edit that one, leaving 32/64 out of their menus). A layout that only repeats conquest's without
 * hand-made areas (a pack's co-op layers) gets the best bot layer in the first pass, and shipped objects keep
 * their regenerated areas, so a second pass changes nothing.
 * v12: bots need the level's AI setup (AI/AI.ai, whose ai.init gives the AI the terrain) as well as its
 * navigation data (AIPathFinding/). Up to v11 a GTSData/ folder counted as navigation, but it holds only the
 * meshes navigation is built from: Desert Conflict's Highway Tampa has it and no AI.ai, got bot layers, and
 * its bot games crashed at load (no terrain for the AI). A level without both now gets no bot layers, and the
 * bot listings of its Info/&lt;level&gt;.desc (ai="1", co-op, sp2, sp3) are removed.
 */
final class MapSizes {
    interface Progress { void report(String message); }

    private static final String DONE = ".mapsizes-v12";
    /** Each level's server.zip (length and time) as the last apply left it: a map copied in later (over USB or
     *  with Add maps), or replaced, differs and gets its bot layers at the next apply. */
    private static final String STAMPS = ".mapsizes-levels";
    /** The line every generated areas file carries: such a file is ours to regenerate. */
    static final String GENERATED = "generated from the control points (OpenBF2 Android port)";
    private static final String[] SIZES = {"16", "32", "64"};

    /** Whether the bot layers are up to date: this version ran, and no map was added or replaced since. */
    static boolean done(File game) {
        return new File(game, DONE).exists() && changed(game).isEmpty();
    }

    /** Every level folder of the game: mods/&lt;mod&gt;/Levels/&lt;level&gt;. */
    private static List<File> levels(File game) {
        List<File> out = new ArrayList<>();
        File[] mods = new File(game, "mods").listFiles();
        if (mods != null) for (File mod : mods) {
            // Project Reality's maps come with their own bot layers for each player size
            if (mod.getName().equalsIgnoreCase(PrImport.MOD_NAME)) continue;
            // "Levels" in DICE's mods, "levels" in some others
            File[] kids = mod.listFiles();
            File dir = null;
            if (kids != null) for (File k : kids) if (k.isDirectory() && k.getName().equalsIgnoreCase("levels")) dir = k;
            File[] levels = dir != null ? dir.listFiles() : null;
            if (levels != null) for (File level : levels) if (level.isDirectory()) out.add(level);
        }
        return out;
    }

    private static String key(File level) {
        return (level.getParentFile().getParentFile().getName() + "/" + level.getName()).toLowerCase(Locale.ROOT);
    }

    private static String stamp(File level) {
        File server = new File(level, "server.zip");
        return server.isFile() ? server.length() + " " + server.lastModified() : "-";
    }

    /** The levels whose server.zip differs from what the last apply left: new, replaced or never stamped. */
    private static List<File> changed(File game) {
        Map<String, String> stamps = new java.util.HashMap<>();
        File file = new File(game, STAMPS);
        if (file.isFile()) try {
            for (String line : new String(readAll(new FileInputStream(file)), StandardCharsets.UTF_8).split("\n")) {
                int tab = line.indexOf('\t');
                if (tab > 0) stamps.put(line.substring(0, tab), line.substring(tab + 1));
            }
        } catch (Exception e) {
            // unreadable: every level counts as changed, and the next apply writes it again
        }
        List<File> out = new ArrayList<>();
        for (File level : levels(game)) if (!stamp(level).equals(stamps.get(key(level)))) out.add(level);
        return out;
    }

    private static void writeStamps(File game) throws Exception {
        StringBuilder text = new StringBuilder();
        for (File level : levels(game)) text.append(key(level)).append('\t').append(stamp(level)).append('\n');
        try (OutputStream out = new FileOutputStream(new File(game, STAMPS))) {
            out.write(text.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Forgets every version's marker: a new copy of the game files is regenerated on the next apply. */
    static void reset(File game) {
        File[] marks = game.listFiles((d, n) -> n.startsWith(".mapsizes-"));
        if (marks != null) for (File m : marks) m.delete();
    }

    /** The modes a conquest layout of this size is copied to. */
    private static String[] targets(String size) {
        if (size.equals("32")) return new String[] {"gpm_coop", "sp2"};
        if (size.equals("64")) return new String[] {"gpm_coop", "sp3"};
        return new String[] {"gpm_coop"};
    }

    /** The bot layers of every level when this version has not run yet, otherwise of the levels added or
     *  replaced since the last apply; then every level is stamped. */
    static void apply(File game, Progress progress) throws Exception {
        final boolean all = !new File(game, DONE).exists();
        for (File level : all ? levels(game) : changed(game)) {
            progress.report((all ? "Adding bots to every map size...\n" : "Adding bots to new maps...\n")
                    + level.getParentFile().getParentFile().getName() + " / " + level.getName());
            try {
                level(level);
            } catch (Exception e) {
                // one broken level must not stop the others
            }
        }
        writeStamps(game);
        new FileOutputStream(new File(game, DONE)).close();
    }

    /** The bot layers of one level folder. Idempotent. */
    static void level(File level) throws Exception {
        File server = new File(level, "server.zip");
        if (!server.isFile()) return;
        Map<String, String> names = new LinkedHashMap<>(); // lower-case -> stored name
        try (ZipFile z = new ZipFile(server)) {
            for (java.util.Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements();) {
                String n = e.nextElement().getName();
                names.put(n.toLowerCase(Locale.ROOT), n);
            }
        }
        // bots need the level's AI setup (AI/AI.ai) and navigation data (AIPathFinding/); GTSData/ alone is
        // only what navigation is built from. Without them a bot game cannot load, so none is listed.
        boolean navigation = false;
        for (String n : names.keySet()) navigation |= n.startsWith("aipathfinding/");
        if (!navigation || !names.containsKey("ai/ai.ai")) {
            unlist(level);
            return;
        }
        Map<String, byte[]> add = new LinkedHashMap<>();
        java.util.Set<String> drop = new java.util.HashSet<>();   // lower-case names of replaced entries
        List<String> sizes = new ArrayList<>();
        try (ZipFile z = new ZipFile(server)) {
            for (String size : SIZES) {
                String cqObjects = names.get("gamemodes/gpm_cq/" + size + "/gameplayobjects.con");
                if (cqObjects == null) continue; // no conquest layout of this size
                String cqAreas = names.get("gamemodes/gpm_cq/" + size + "/ai/strategicareas.ai");
                byte[] objects = read(z, cqObjects), cqAreaData = cqAreas != null ? read(z, cqAreas) : new byte[0];
                if (cqAreas == null)   // a layout without an AI file: a new one beside its objects
                    cqAreas = cqObjects.substring(0, cqObjects.length() - "GamePlayObjects.con".length()) + "AI/StrategicAreas.ai";
                // conquest 32/64 ship empty areas; areas copied from conquest are retail ones
                final boolean retailAreas = hasAreas(cqAreaData) && !generated(cqAreaData);
                boolean listed = false;
                for (String mode : targets(size)) {
                    String objectsName = modeName(cqObjects, mode), areasName = modeName(cqAreas, mode);
                    String oldObjects = names.get(objectsName.toLowerCase(Locale.ROOT));
                    String oldAreas = names.get(areasName.toLowerCase(Locale.ROOT));
                    byte[] oldObjectData = oldObjects != null ? read(z, oldObjects) : null;
                    byte[] oldAreaData = oldAreas != null ? read(z, oldAreas) : null;
                    // a layout without control points is an empty placeholder (Dragon Valley, Highway Tampa)
                    final boolean stub = oldObjectData != null && !hasControlPoints(oldObjectData);
                    // objects that get the best bot layer below: what an earlier version wrote here (at 32/64 a
                    // copy of a 16-player layout), or conquest's layout repeated without hand-made areas (a pack
                    // that copied conquest to co-op without areas: Morning Breeze). Any other objects came with
                    // the level or an addon (a community 32/64 layer brings its own navigation data) and are
                    // kept; generated areas beside them are what an earlier pass made for them, and are remade.
                    final boolean generatedAreas = oldAreaData != null && generated(oldAreaData);
                    final boolean ourObjects = (!size.equals("16") && oldObjectData != null && copyOf16(z, names, oldObjectData))
                            || (java.util.Arrays.equals(oldObjectData, objects) && (oldAreaData == null || generatedAreas));
                    byte[] newObjects, newAreas;
                    if (oldObjectData != null && !stub && !ourObjects) {
                        if (oldAreaData != null && !generatedAreas) { listed = true; continue; }
                        newObjects = oldObjectData;            // shipped objects without hand-made areas
                        newAreas = strategicAreas(oldObjectData);
                    } else if (retailAreas) {
                        newObjects = objects;                  // DICE made bot areas for this conquest size
                        newAreas = cqAreaData;
                    } else {
                        // an addon's bot layer of this size in the other bot mode (co-op <-> singleplayer)
                        // comes with navigation data for it; otherwise the 16-player bot layout
                        byte[][] bots = shippedLayer(z, names, mode, size);
                        if (bots == null) bots = botLayout16(z, names, mode, size);
                        if (bots != null) {
                            // the shipped navigation data (AIPathFinding) covers only the 16-player area:
                            // outside it bots cannot find a path and stand still. 32/64-player bot games
                            // therefore play the 16-player bot layout, DICE's areas included, with more bots.
                            newObjects = bots[0];
                            newAreas = bots[1];
                        } else {
                            newObjects = objects;              // no bot layout to use: generated areas
                            newAreas = strategicAreas(objects);
                        }
                    }
                    if (newAreas == null) continue;            // no usable layer of this size: left as it was
                    // what this version would write already there stays (a second pass is a no-op)
                    final boolean sameObjects = oldObjectData != null && java.util.Arrays.equals(oldObjectData, newObjects);
                    final boolean sameAreas = oldAreaData != null && java.util.Arrays.equals(oldAreaData, newAreas);
                    // a replaced entry leaves the zip directory: the zip readers would see the first of two
                    if (!sameObjects) { add.put(objectsName, newObjects); if (oldObjects != null) drop.add(oldObjects.toLowerCase(Locale.ROOT)); }
                    if (!sameAreas) { add.put(areasName, newAreas); if (oldAreas != null) drop.add(oldAreas.toLowerCase(Locale.ROOT)); }
                    listed = true;
                }
                if (listed) sizes.add(size);
            }
        }
        if (!add.isEmpty()) {
            File tmp = new File(level, "server.zip.tmp");
            copy(server, tmp);
            ZipAppend.append(tmp, add, drop);
            if (!tmp.renameTo(server)) throw new Exception("cannot replace " + server);
        }
        if (!sizes.isEmpty()) desc(level, sizes);
    }

    private static boolean hasAreas(byte[] areas) {
        return new String(areas, StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT).contains("createfromcontrolpoint");
    }

    private static boolean generated(byte[] areas) {
        return new String(areas, StandardCharsets.ISO_8859_1).contains(GENERATED);
    }

    private static final Pattern AREA_ID = Pattern.compile("createFromControlPoint\\s+\\S+\\s+(-?\\d+)", Pattern.CASE_INSENSITIVE);

    /** The level's 16-player bot layout to play at 32/64 players: {objects, areas} of singleplayer sp1/16 or
     *  co-op gpm_coop/16 (co-op first for co-op), when it ships hand-made areas that all name control points
     *  of that layout; null when there is none. Never the layer being written itself. */
    private static byte[][] botLayout16(ZipFile z, Map<String, String> names, String mode, String size) throws Exception {
        String[] order = mode.equals("gpm_coop") ? new String[] {"gpm_coop", "sp1"} : new String[] {"sp1", "gpm_coop"};
        for (String from : order) {
            if (from.equals(mode) && size.equals("16")) continue;
            String o = names.get("gamemodes/" + from + "/16/gameplayobjects.con"), a = names.get("gamemodes/" + from + "/16/ai/strategicareas.ai");
            if (o == null || a == null) continue;
            byte[] objects = read(z, o), areas = read(z, a);
            if (!generated(areas) && hasControlPoints(objects) && resolves(objects, areas)) return new byte[][] {objects, areas};
        }
        // no hand-made 16-player bot layer: conquest's 16-player layout, which lies inside the navigation data
        // too, with its own areas when they hold, otherwise generated ones
        String o = names.get("gamemodes/gpm_cq/16/gameplayobjects.con");
        if (o == null || size.equals("16")) return null;
        byte[] objects = read(z, o);
        String a = names.get("gamemodes/gpm_cq/16/ai/strategicareas.ai");
        byte[] areas = a != null ? read(z, a) : null;
        if (areas == null || generated(areas) || !resolves(objects, areas)) areas = strategicAreas(objects);
        return areas != null ? new byte[][] {objects, areas} : null;
    }

    /** The objects are a copy of one of the level's 16-player layouts (what v9 wrote for 32/64). */
    private static boolean copyOf16(ZipFile z, Map<String, String> names, byte[] objects) throws Exception {
        for (String from : new String[] {"sp1", "gpm_coop", "gpm_cq"}) {
            String o = names.get("gamemodes/" + from + "/16/gameplayobjects.con");
            if (o != null && java.util.Arrays.equals(read(z, o), objects)) return true;
        }
        return false;
    }

    /** The other bot mode's layer of this size (sp2/sp3 for co-op, co-op for singleplayer), when the level or an
     *  addon ships it with hand-made areas that hold: {objects, areas}; null otherwise. */
    private static byte[][] shippedLayer(ZipFile z, Map<String, String> names, String mode, String size) throws Exception {
        if (size.equals("16")) return null;
        String other = mode.equals("gpm_coop") ? (size.equals("32") ? "sp2" : "sp3") : "gpm_coop";
        String o = names.get("gamemodes/" + other + "/" + size + "/gameplayobjects.con");
        String a = names.get("gamemodes/" + other + "/" + size + "/ai/strategicareas.ai");
        if (o == null || a == null) return null;
        byte[] objects = read(z, o), areas = read(z, a);
        if (generated(areas) || !hasControlPoints(objects) || copyOf16(z, names, objects) || !resolves(objects, areas)) return null;
        return new byte[][] {objects, areas};
    }

    /** Every control-point area names a control point the layout defines, and there is at least one area. */
    private static boolean resolves(byte[] objects, byte[] areas) {
        java.util.Collection<Integer> ids =
                controlPointIds(new String(objects, StandardCharsets.ISO_8859_1).replace("\r", "")).values();
        String text = new String(areas, StandardCharsets.ISO_8859_1);
        Matcher m = AREA_ID.matcher(text);
        boolean any = false;
        while (m.find()) {
            if (!ids.contains(Integer.parseInt(m.group(1)))) return false;
            any = true;
        }
        return any || text.toLowerCase(Locale.ROOT).contains("aistrategicarea.create ");
    }

    private static boolean hasControlPoints(byte[] objects) {
        return CP_TEMPLATE.matcher(new String(objects, StandardCharsets.ISO_8859_1)).find();
    }

    private static final Pattern CP_TEMPLATE = Pattern.compile("ObjectTemplate\\.create\\s+ControlPoint\\s+(\\S+)");
    /** A template block starts at ObjectTemplate.create/activeSafe <type> <name>; Object.create ends it. */
    private static final Pattern TEMPLATE_LINE = Pattern.compile("^\\s*ObjectTemplate\\.(?:create|activeSafe)\\s+(\\S+)\\s+(\\S+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern OBJECT_LINE = Pattern.compile("^\\s*Object\\.create\\s", Pattern.CASE_INSENSITIVE);
    /** The control point's own property; spawn points carry setControlPointId, which this must not match. */
    private static final Pattern CP_ID = Pattern.compile("^\\s*ObjectTemplate\\.controlPointId\\s+(-?\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PLACED = Pattern.compile("Object\\.create\\s+(\\S+)\\s*\\n(.*?)(?=\\n\\s*\\n|\\n\\s*rem|\\z)", Pattern.DOTALL);
    private static final Pattern POSITION = Pattern.compile("Object\\.absolutePosition\\s+(\\S+)/(\\S+)/(\\S+)");
    private static final Pattern LAYER = Pattern.compile("Object\\.layer\\s+(\\d+)");

    /** Each control point template's id (ObjectTemplate.controlPointId), by lower-case template name. */
    static Map<String, Integer> controlPointIds(String text) {
        Map<String, Integer> ids = new java.util.HashMap<>();
        String current = null;
        for (String line : text.split("\n")) {
            Matcher t = TEMPLATE_LINE.matcher(line);
            if (t.find()) {
                current = t.group(1).equalsIgnoreCase("ControlPoint") ? t.group(2).toLowerCase(Locale.ROOT) : null;
                continue;
            }
            if (OBJECT_LINE.matcher(line).find()) { current = null; continue; }
            if (current == null) continue;
            Matcher id = CP_ID.matcher(line);
            if (id.find()) ids.put(current, Integer.parseInt(id.group(1)));
        }
        return ids;
    }

    /** AI strategic areas for a layout that ships none: one per control point (named by the point's own id,
     *  which is what the engine binds an area to), on the point's layer, linked to its neighbours (a spanning
     *  tree, so every area is reachable, plus each point's two nearest). Points without an id are left out. */
    static byte[] strategicAreas(byte[] objects) {
        String text = new String(objects, StandardCharsets.ISO_8859_1).replace("\r", "");
        Map<String, Integer> templates = controlPointIds(text);
        List<String> names = new ArrayList<>(), layers = new ArrayList<>();
        List<Integer> ids = new ArrayList<>();
        List<double[]> at = new ArrayList<>();
        Matcher m = PLACED.matcher(text);
        while (m.find()) {
            Integer id = templates.get(m.group(1).toLowerCase(Locale.ROOT));
            if (id == null || id < 0 || ids.contains(id)) continue;   // not a control point, no id, or placed twice
            Matcher p = POSITION.matcher(m.group(2));
            if (!p.find()) continue;
            Matcher l = LAYER.matcher(m.group(2));
            names.add(m.group(1));
            ids.add(id);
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
            // AIStrategicObjectManager::addNeighbour drops edges whose areas have different layer
            // tags; keep every generated area in a mode on layer 1 so 32/64 graphs stay connected.
            out.append("aiStrategicArea.createFromControlPoint ").append(names.get(i)).append(' ').append(ids.get(i))
               .append(" 50\r\naiStrategicArea.layer 1\r\n\r\n");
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

    /** The Info/*.desc the game reads: Info/&lt;level&gt;.desc, or the first one when none has that name. */
    private static File descFile(File level) {
        File info = null;
        File[] kids = level.listFiles();
        if (kids != null) for (File k : kids) if (k.isDirectory() && k.getName().equalsIgnoreCase("Info")) info = k;
        File[] descs = info == null ? null : info.listFiles((d, n) -> n.toLowerCase(Locale.ROOT).endsWith(".desc"));
        if (descs == null || descs.length == 0) return null;
        // some levels ship a second one beside it (FuShe Pass, Dalian Plant: <level>_AI.desc), and the file
        // system lists them in any order
        java.util.Arrays.sort(descs);
        File f = descs[0];
        for (File d : descs) if (d.getName().equalsIgnoreCase(level.getName() + ".desc")) f = d;
        return f;
    }

    /** A level bots cannot play: its desc lists no bot game (no ai="1", no co-op, sp2 or sp3 entries). */
    private static void unlist(File level) throws Exception {
        File f = descFile(level);
        if (f == null) return;
        String text = new String(readAll(new FileInputStream(f)), StandardCharsets.ISO_8859_1);
        String out = text.replaceAll("(<maptype[^>]*?)\\s+ai=\"1\"", "$1");
        for (String mode : new String[] {"gpm_coop", "sp2", "sp3"})
            out = out.replaceAll("(?is)[ \\t]*<mode\\s+type=\"" + mode + "\"\\s*>.*?</mode>[ \\t]*\\r?\\n?", "");
        if (!out.equals(text)) try (OutputStream o = new FileOutputStream(f)) { o.write(out.getBytes(StandardCharsets.ISO_8859_1)); }
    }

    /** Info/<level>.desc: maptype entries (ai="1") of every bot mode for every size conquest has AI areas for. */
    private static void desc(File level, List<String> sizes) throws Exception {
        File f = descFile(level);
        if (f == null) return;
        File info = f.getParentFile();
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
     *  which is written again after them (less the records of the replaced names in {@code drop}, lower
     *  case) with the new entries' records and a new end record. A dropped entry's data stays in the file,
     *  unreferenced: the zip readers (Java's and the engine's minizip) go by the directory. */
    static final class ZipAppend {
        static void append(File zip, Map<String, byte[]> entries, java.util.Set<String> drop) throws Exception {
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
                // the kept records, checked whole before anything is written
                ByteArrayOutputStream central = new ByteArrayOutputStream();
                int at = 0, records = 0, kept = 0;
                while (at + 46 <= directory.length && u32(directory, at) == 0x02014b50L) {
                    int nameLength = u16(directory, at + 28);
                    int size = 46 + nameLength + u16(directory, at + 30) + u16(directory, at + 32);
                    if (at + size > directory.length) break;
                    String name = new String(directory, at + 46, nameLength, StandardCharsets.UTF_8);
                    if (!drop.contains(name.toLowerCase(Locale.ROOT))) { central.write(directory, at, size); kept++; }
                    records++;
                    at += size;
                }
                if (at != directory.length || records != count) throw new Exception("unexpected zip directory in " + zip);
                count = kept;
                f.setLength(cdOffset);
                f.seek(cdOffset);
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
