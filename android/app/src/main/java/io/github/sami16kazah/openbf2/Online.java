package io.github.sami16kazah.openbf2;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * The online (GameSpy protocol) service the game uses for internet play: logins, the server list, CD keys
 * and statistics. GameSpy is gone; community services run the same protocol. The engine looks every
 * GameSpy name up under the chosen provider's domain (+onlineProviderConfig, a provider file; see the
 * engine's MatchMaking/OnlineProvider.h): gpcm.gamespy.com as gpcm.openspy.net, and so on. LAN games do not
 * use any of it. The choice is game/.online (a number); the provider file is written into the app's files
 * when the game starts.
 */
final class Online {
    static final String[] NAMES = {"Off (LAN only)", "OpenSpy", "BF2Hub", "Your own PRMasterServer"};
    /**
     * The provider file's "services" for each choice, checked from a PC on 2026-12-03. OpenSpy answers under its
     * own domain (availability, login, search, server list and statistics). BF2Hub's own names (bf2hub.com) point
     * at hosts that answer none of them; its game services answer under the bf2hub.p.bf2.org zone, which has no
     * name for the server list (battlefield2.ms14), so that one goes to the zone's master host, where the server
     * list port answers.
     */
    private static final String[] SERVICES = {null,
            "\"*\": \"openspy.net\"",
            "\"*\": \"bf2hub.p.bf2.org\", \"ms14\": \"battlefield2.master.bf2hub.p.bf2.org\"", null};
    static final int OFF = 0, OPENSPY = 1, BF2HUB = 2, OWN = 3, DEFAULT = OPENSPY;
    /** Every name of the engine's list (MatchMaking/OnlineProvider.cpp, kLabels). */
    private static final String[] LABELS = {"available", "ms14", "master", "gpcm", "gpsp", "gamestats", "BF2Web",
            "stage-net", "eapusher", "natneg1", "natneg2", "natneg3"};

    private Online() {}

    static int current(File game) {
        try (FileInputStream in = new FileInputStream(new File(game, ".online"))) {
            byte[] b = new byte[8];
            int n = in.read(b);
            int v = Integer.parseInt(new String(b, 0, Math.max(n, 0), StandardCharsets.ISO_8859_1).trim());
            if (v >= 0 && v < NAMES.length) return v;
        } catch (Exception ignored) {
        }
        return DEFAULT;
    }

    /**
     * The address of the player's own PRMasterServer (github.com/realitymod/PRMasterServer, a program that somebody
     * runs on a PC or server: logins, accounts, the server list and CD keys on one address), or "" when none is set:
     * game/.online-address. It is not a public service, so there is no address to fill in here.
     */
    static String address(File game) {
        try {
            String s = new String(java.nio.file.Files.readAllBytes(new File(game, ".online-address").toPath()),
                    StandardCharsets.ISO_8859_1).trim();
            return validAddress(s) ? s : "";
        } catch (Exception e) {
            return "";
        }
    }

    static boolean setAddress(File game, String address) {
        String s = address.trim();
        if (!validAddress(s)) return false;
        try (FileOutputStream out = new FileOutputStream(new File(game, ".online-address"))) {
            out.write(s.getBytes(StandardCharsets.ISO_8859_1));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Four numbers up to 255, or a host name. */
    static boolean validAddress(String s) {
        if (s.matches("[0-9.]+")) {
            String[] p = s.split("\\.", -1);
            if (p.length != 4) return false;
            for (String n : p) if (!n.matches("\\d{1,3}") || Integer.parseInt(n) > 255) return false;
            return true;
        }
        return s.length() <= 253 && s.matches("(?i)[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+");
    }

    /** The provider file's "services" of a choice, or null when it has none (off, or no address yet). */
    static String services(int choice, String address) {
        if (choice != OWN) return SERVICES[choice];
        if (!validAddress(address)) return null;
        StringBuilder s = new StringBuilder();
        for (String label : LABELS) s.append(s.length() == 0 ? "" : ", ").append('"').append(label).append("\": \"").append(address).append('"');
        return s.toString();
    }

    static void set(File game, int choice) {
        try (FileOutputStream out = new FileOutputStream(new File(game, ".online"))) {
            out.write(Integer.toString(choice).getBytes(StandardCharsets.ISO_8859_1));
        } catch (Exception ignored) {
        }
    }

    /** Whether the games the phone creates (Multiplayer > Create Local) are internet games: game/.online-host. */
    static boolean hostOnInternet(File game) {
        return new File(game, ".online-host").isFile();
    }

    static void setHostOnInternet(File game, boolean on) {
        File f = new File(game, ".online-host");
        try {
            if (on) new FileOutputStream(f).close(); else f.delete();
        } catch (Exception ignored) {
        }
    }

    /**
     * BF2's menu has no internet choice: Create Local copies the profile's GameServerSettings.setInternet (the
     * Default profile's sv.internet) to the server, and an internet server announces itself to the online
     * service, which lists it under Join Internet. Every profile gets the launcher's choice (and 0 when online
     * play is off) each time the game starts.
     */
    static void applyHosting(File game, File state) {
        String value = hostOnInternet(game) && current(game) != OFF ? "1" : "0";
        File[] profiles = new File(state, "OpenBF2/Profiles").listFiles();
        if (profiles == null) return;
        for (File profile : profiles) {
            File con = new File(profile, "ServerSettings.con");
            if (!con.isFile()) continue;
            try {
                StringBuilder out = new StringBuilder();
                boolean changed = false;
                try (java.io.BufferedReader in = new java.io.BufferedReader(
                        new java.io.InputStreamReader(new FileInputStream(con), StandardCharsets.ISO_8859_1))) {
                    for (String line; (line = in.readLine()) != null; ) {
                        String name = line.trim().split("\\s+")[0];
                        String now = line;
                        if (name.equalsIgnoreCase("GameServerSettings.setInternet")) now = "GameServerSettings.setInternet " + value;
                        else if (name.equalsIgnoreCase("sv.internet")) now = "sv.internet " + value;
                        changed |= !now.equals(line);
                        out.append(now).append('\n');   // the engine writes its profiles with \n
                    }
                }
                if (changed) try (FileOutputStream w = new FileOutputStream(con)) {
                    w.write(out.toString().getBytes(StandardCharsets.ISO_8859_1));
                }
            } catch (Exception ignored) {
            }
        }
    }

    /** The provider file for the current choice, written into dir; null when online play is off. */
    static File providerFile(File game, File dir) {
        int choice = current(game);
        String services = services(choice, address(game)), name = choice == OWN ? "PRMasterServer" : NAMES[choice];
        if (services == null) return null;
        File f = new File(dir, "online-" + name.toLowerCase(java.util.Locale.ROOT) + ".json");
        String json = "{\n  \"schema\": 1,\n  \"provider\": \"" + name + "\",\n  \"services\": { "
                + services + " }\n}\n";
        try {
            dir.mkdirs();
            try (FileOutputStream out = new FileOutputStream(f)) { out.write(json.getBytes(StandardCharsets.UTF_8)); }
            return f;
        } catch (Exception e) {
            return null;
        }
    }
}
