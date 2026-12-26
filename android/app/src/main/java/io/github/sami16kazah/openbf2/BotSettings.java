package io.github.sami16kazah.openbf2;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Bot count and skill. mods/bf2/AI/AIDefault.ai documents the switch: aiSettings.overrideMenuSettings 1
 * makes the AI use its own bot count (setMaxNBots, humans not counted) and skill (0..1) in every game -
 * singleplayer, co-op and LAN hosting - instead of the menu's (singleplayer at 16 players otherwise forces
 * 16). The co-op server settings (sv.coopBotCount / sv.coopBotDifficulty) are kept in step. The same as
 * tools/bot_settings.py on a PC.
 */
final class BotSettings {
    private static final String BEGIN = "rem [OpenBF2 Android: bot settings]", END = "rem [/OpenBF2 Android: bot settings]";

    /** Every installed mod (bf2, xpack = Special Forces, added mods) gets the same settings. */
    static void apply(File game, int bots, int skill) {
        File[] mods = new File(game, "mods").listFiles();
        if (mods != null) for (File mod : mods) {
            baseAI(game, mod);
            applyMod(mod, bots, skill);
        }
    }

    /**
     * The game runs the bot scripts (AIDefault.ai, AIBehaviours.ai, the radio messages and strategies) from
     * the played mod's own AI folder. Battlefield 2 and Special Forces ship one; a mod made without bots
     * (Desert Conflict) has none, and its bot games would run without them. Such a mod gets Battlefield 2's
     * (files it lacks only, never one of its own replaced).
     */
    private static void baseAI(File game, File mod) {
        if (!mod.isDirectory() || mod.getName().equalsIgnoreCase("bf2")) return;
        if (child(mod, "mod.desc") == null) return;                       // not a mod (a folder of copies)
        File[] base = new File(game, "mods/bf2/AI").listFiles();
        if (base == null) return;
        File ai = null;
        File[] kids = mod.listFiles();
        if (kids != null) for (File k : kids) if (k.isDirectory() && k.getName().equalsIgnoreCase("AI")) ai = k;
        if (ai != null && child(ai, "AIDefault.ai") != null) return;   // the mod's own bot scripts
        if (ai == null) ai = new File(mod, "AI");
        if (!ai.isDirectory() && !ai.mkdirs()) return;
        for (File f : base) {
            if (!f.isFile() || child(ai, f.getName()) != null) continue;
            File tmp = new File(ai, f.getName() + ".tmp");
            try (InputStream in = new FileInputStream(f); OutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } catch (Exception e) {
                tmp.delete();
                continue;
            }
            if (!tmp.renameTo(new File(ai, f.getName()))) tmp.delete();
        }
    }

    private static File child(File dir, String name) {
        File[] kids = dir.listFiles();
        if (kids != null) for (File k : kids) if (k.isFile() && k.getName().equalsIgnoreCase(name)) return k;
        return null;
    }

    private static void applyMod(File mod, int bots, int skill) {
        try {
            File ai = new File(mod, "AI/AIDefault.ai");
            if (!ai.isFile()) {
                File[] kids = new File(mod, "AI").listFiles();
                if (kids != null) for (File k : kids) if (k.getName().equalsIgnoreCase("AIDefault.ai")) ai = k;
            }
            if (!ai.isFile()) return;
            String text = read(ai).replace("\r\n", "\n");
            int b = text.indexOf(BEGIN);
            if (b >= 0) {
                int e = text.indexOf(END, b);
                if (e >= 0) {
                    int after = e + END.length();
                    if (after < text.length() && text.charAt(after) == '\n') after++;
                    text = text.substring(0, b) + text.substring(after);
                }
            }
            String block = BEGIN + "\naiSettings.overrideMenuSettings 1\naiSettings.setMaxNBots " + bots
                    + "\naiSettings.maxBotsIncludeHumans 0\naiSettings.setBotSkill "
                    + String.format(java.util.Locale.ROOT, "%.2f", skill / 100f) + "\n" + END + "\n";
            int at = text.indexOf("run BotNames.ai");   // after the stock defaults, so it wins
            if (at < 0) at = text.length();
            write(ai, (text.substring(0, at) + block + "\n" + text.substring(at)).replace("\n", "\r\n"));
            File server = new File(mod, "Settings/ServerSettings.con");
            if (server.isFile()) {
                setLine(server, "sv.coopBotCount", Integer.toString(bots));
                setLine(server, "sv.coopBotDifficulty", Integer.toString(skill));
            }
        } catch (Exception ignored) {
        }
    }

    /** The last count and skill written (sv.coopBotCount / sv.coopBotDifficulty), or the fallbacks. */
    static int[] current(File game, int bots, int skill) {
        int[] v = {bots, skill};
        try {
            File server = new File(game, "mods/bf2/Settings/ServerSettings.con");
            if (!server.isFile()) server = new File(game, PrImport.FOLDER + "/Settings/ServerSettings.con");   // Project Reality alone
            for (String line : read(server).split("\n")) {
                String[] f = line.trim().split("\\s+");
                if (f.length < 2) continue;
                if (f[0].equalsIgnoreCase("sv.coopBotCount")) v[0] = Integer.parseInt(f[1]);
                if (f[0].equalsIgnoreCase("sv.coopBotDifficulty")) v[1] = Integer.parseInt(f[1]);
            }
        } catch (Exception ignored) {
        }
        return v;
    }

    private static void setLine(File con, String name, String value) throws Exception {
        StringBuilder out = new StringBuilder();
        boolean found = false;
        for (String line : read(con).replace("\r", "").split("\n", -1)) {
            String[] f = line.trim().split("\\s+");
            if (f.length >= 1 && f[0].equalsIgnoreCase(name)) { out.append(name).append(' ').append(value).append('\n'); found = true; }
            else if (!line.isEmpty()) out.append(line).append('\n');
        }
        if (!found) out.append(name).append(' ').append(value).append('\n');
        write(con, out.toString());
    }

    private static String read(File f) throws Exception {
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int n = 0;
            while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
            return new String(b, 0, n, StandardCharsets.ISO_8859_1);
        }
    }

    private static void write(File f, String text) throws Exception {
        try (OutputStream out = new FileOutputStream(f)) { out.write(text.getBytes(StandardCharsets.ISO_8859_1)); }
    }

    private BotSettings() {}
}
