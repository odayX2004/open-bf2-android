package io.github.sami16kazah.openbf2;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The Project Reality server the launcher starts, or the one it joins. The mod's own pages for that open only with its
 * Windows launcher, so the server's name, password, maps (each with a mode and a layer: a player size with its own
 * flags and vehicles) and rounds are chosen here and the game goes straight into it. The maps are the ones whose
 * files are in the game folder, with the modes their own descriptions list. The choice is kept in the game folder's
 * .pr-match, one value per line: a name, a space and the value.
 */
final class PrMatch {
    /** One layer of a map: a mode and a player size. */
    static final class Layer {
        final String mode, name;
        final int size;

        Layer(String mode, int size, String name) { this.mode = mode; this.size = size; this.name = name; }

        boolean bots() { return mode.equals(COOP); }
    }

    /** A map in the game folder with everything it can be played as. */
    static final class Map {
        final String folder, title;
        final List<Layer> layers = new ArrayList<>();

        Map(String folder, String title) { this.folder = folder; this.title = title; }

        Layer layer(String mode, int size) {
            for (Layer l : layers) if (l.mode.equals(mode) && l.size == size) return l;
            return null;
        }
    }

    /** One entry of the server's map list. */
    static final class Entry {
        final String map, mode;
        final int size;

        Entry(String map, String mode, int size) { this.map = map; this.mode = mode; this.size = size; }
    }

    static final String COOP = "gpm_coop";
    /** The modes in the order they are offered, and what the mod calls them. Others are not games to host. */
    private static final String[][] MODES = {{COOP, "Co-op with bots"}, {"gpm_cq", "Assault and Secure"},
            {"gpm_insurgency", "Insurgency"}, {"gpm_skirmish", "Skirmish"}, {"gpm_cnc", "Command and Control"},
            {"gpm_vehicles", "Vehicle Warfare"}, {"gpm_gungame", "Gun Game"}};
    private static final Pattern MODE = Pattern.compile("(?is)<mode\\s+type\\s*=\\s*\"([^\"]*)\"\\s*>(.*?)</mode>");
    private static final Pattern LAYER = Pattern.compile("(?i)<maptype([^>]*)>");
    /** The most players a server has (the mod's scripts refuse a hundred or more). */
    static final int MOST_PLAYERS = 64;

    String name = "Player" + (100 + new java.util.Random().nextInt(900));
    String server = "", password = "";
    /** The time limit of a round: 0 = the mod's own (4 hours). */
    int rounds = 1, minutes;
    final List<Entry> maps = new ArrayList<>();
    /** The server on the local network to join (with its password), or empty to start the one above. */
    String address = "", joinPassword = "";
    int port;

    private static File file(File game) { return new File(game, ".pr-match"); }

    static PrMatch load(File game) {
        PrMatch m = new PrMatch();
        List<String> lines;
        try {
            lines = Files.readAllLines(file(game).toPath(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return m;
        }
        for (String line : lines) {
            int at = line.indexOf(' ');
            if (at < 0) continue;
            String value = line.substring(at + 1);
            try {
                switch (line.substring(0, at)) {
                    case "name": m.name = playerName(value); break;
                    case "server": m.server = text(value); break;
                    case "password": m.password = password(value); break;
                    case "rounds": m.rounds = Integer.parseInt(value); break;
                    case "minutes": m.minutes = Integer.parseInt(value); break;
                    case "map":
                        String[] f = value.split(" ");
                        m.maps.add(new Entry(f[0], f[1], Integer.parseInt(f[2])));
                        break;
                    case "address": m.address = value; break;
                    case "port": m.port = Integer.parseInt(value); break;
                    case "join-password": m.joinPassword = password(value); break;
                    default:
                }
            } catch (Exception ignored) {
                // a damaged line: its default stays
            }
        }
        return m;
    }

    void save(File game) throws Exception {
        StringBuilder out = new StringBuilder("name " + playerName(name) + "\nserver " + text(server) + "\npassword " + password(password)
                + "\nrounds " + rounds + "\nminutes " + minutes + "\n");
        for (Entry e : maps) out.append("map ").append(e.map).append(' ').append(e.mode).append(' ').append(e.size).append('\n');
        if (!address.isEmpty())
            out.append("address ").append(address).append("\nport ").append(port).append("\njoin-password ").append(password(joinPassword)).append('\n');
        write(file(game), out.toString());
    }

    private static void write(File f, String text) throws Exception {
        try (FileOutputStream out = new FileOutputStream(f)) { out.write(text.getBytes(StandardCharsets.UTF_8)); }
    }

    /** Letters, digits and a few signs, as the game accepts in a profile's name. */
    static String playerName(String text) {
        String s = text.replaceAll("[^A-Za-z0-9_-]", "");
        return s.isEmpty() ? "Player" : s.substring(0, Math.min(s.length(), 20));
    }

    /** A server's name: plain characters that cannot end the quotes of a script line. */
    static String text(String text) {
        String s = text.replaceAll("[^A-Za-z0-9 .,:!?()\\[\\]'+*#&_-]", "").trim();
        return s.substring(0, Math.min(s.length(), 32));
    }

    static String password(String text) {
        String s = text.replaceAll("[^A-Za-z0-9_-]", "");
        return s.substring(0, Math.min(s.length(), 16));
    }

    /** The maps in the game folder with their modes and layers, by title. */
    static List<Map> maps(File game) {
        List<Map> out = new ArrayList<>();
        File[] folders = child(new File(game, PrImport.FOLDER), "levels").listFiles();
        if (folders != null) for (File f : folders) {
            File desc = child(child(f, "info"), f.getName() + ".desc");
            if (!desc.isFile() || !child(f, "server.zip").isFile() || !child(f, "client.zip").isFile()) continue;
            try {
                String text = new String(Files.readAllBytes(desc.toPath()), StandardCharsets.ISO_8859_1).replaceAll("(?s)<!--.*?-->", "");
                Matcher title = Pattern.compile("(?is)<name>(.*?)</name>").matcher(text);
                String shown = title.find() ? title.group(1).trim() : "";
                Map m = new Map(f.getName(), shown.isEmpty() ? f.getName().replace('_', ' ') : shown);
                for (String[] mode : MODES) {
                    Matcher part = MODE.matcher(text);
                    while (part.find()) {
                        if (!part.group(1).trim().equalsIgnoreCase(mode[0])) continue;
                        Matcher layer = LAYER.matcher(part.group(2));
                        while (layer.find()) {
                            int size = number(attribute(layer.group(1), "players"));
                            if (size <= 0 || m.layer(mode[0], size) != null) continue;
                            m.layers.add(new Layer(mode[0], size, mode[1] + ", " + layerName(attribute(layer.group(1), "type"), size)));
                        }
                    }
                }
                if (!m.layers.isEmpty()) out.add(m);
            } catch (Exception ignored) {
                // a map whose description cannot be read is not offered
            }
        }
        out.sort((a, b) -> a.title.compareToIgnoreCase(b.title));
        return out;
    }

    static Map map(List<Map> maps, String folder) {
        for (Map m : maps) if (m.folder.equalsIgnoreCase(folder)) return m;
        return null;
    }

    static String modeName(String mode) {
        for (String[] m : MODES) if (m[0].equalsIgnoreCase(mode)) return m[1];
        return mode;
    }

    private static String layerName(String type, int size) {
        String t = type.toLowerCase(Locale.ROOT);
        String kind = t.contains("infantry") ? "infantry layer" : t.contains("alternative") ? "alternative layer"
                : t.contains("large") ? "large layer" : t.contains("fullassets") ? "standard layer" : "layer";
        return kind + " " + size;
    }

    private static int number(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String attribute(String tag, String name) {
        Matcher m = Pattern.compile("(?i)\\b" + name + "\\s*=\\s*\"([^\"]*)\"").matcher(tag);
        return m.find() ? m.group(1).trim() : "";
    }

    private static File child(File dir, String name) {
        File[] kids = dir.listFiles();
        if (kids != null) for (File k : kids) if (k.getName().equalsIgnoreCase(name)) return k;
        return new File(dir, name);
    }

    /** The mod has two sets of shaders and takes the plain one when this file exists. The other one writes every pixel's
     *  depth in the shader, which costs phone GPUs a lot (they can no longer skip hidden pixels): only for High. */
    static void applyShaders(File game, boolean high) {
        File low = new File(child(new File(game, PrImport.FOLDER), "vars"), "lowShaders");
        try {
            if (high) low.delete();
            else if (low.getParentFile().isDirectory() || low.getParentFile().mkdirs()) low.createNewFile();
        } catch (Exception ignored) {
        }
    }

    /** The scripts the engine takes the server's settings and maps from (BF2_PR_SERVER, BF2_PR_MAPS). Local network
     *  only: hosting the mod on the internet needs a licence of its team. */
    void writeServer(File settings, File list) throws Exception {
        write(settings, "sv.serverName \"" + (text(server).isEmpty() ? playerName(name) + "'s server" : text(server)) + "\"\nsv.password \""
                + password(password) + "\"\nsv.internet 0\nsv.roundsPerMap " + Math.max(1, rounds) + "\n");
        StringBuilder out = new StringBuilder();
        for (Entry e : maps)
            out.append("maplist.append \"").append(e.map).append("\" \"").append(e.mode).append("\" ").append(e.size).append('\n');
        write(list, out.toString());
    }

    /** The engine's arguments for this server. */
    List<String> arguments() {
        List<String> out = new ArrayList<>();
        if (!address.isEmpty()) {
            out.addAll(Arrays.asList("+joinServer", address, "+port", Integer.toString(port)));
            if (!password(joinPassword).isEmpty()) out.addAll(Arrays.asList("+password", password(joinPassword)));
        } else if (!maps.isEmpty()) {
            int most = 0;
            for (Entry e : maps) most = Math.max(most, e.size);
            Entry first = maps.get(0);
            out.addAll(Arrays.asList("+hostServer", "1", "+loadLevel", first.map, "+gameMode", first.mode,
                    "+maxPlayers", Integer.toString(Math.min(most, MOST_PLAYERS))));
            if (first.mode.equals(COOP)) out.addAll(Arrays.asList("+ai", "1"));
        }
        out.addAll(Arrays.asList("+playerName", playerName(name)));
        return out;
    }
}
