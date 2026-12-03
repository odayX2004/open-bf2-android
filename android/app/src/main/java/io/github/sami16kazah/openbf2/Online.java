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
    static final String[] NAMES = {"Off (LAN only)", "OpenSpy", "BF2Hub"};
    /** The provider's own domain: every BF2 service name resolves under it (checked 2026-12-03). */
    private static final String[] DOMAINS = {null, "openspy.net", "bf2hub.com"};
    static final int OFF = 0, OPENSPY = 1, BF2HUB = 2, DEFAULT = OPENSPY;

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

    static void set(File game, int choice) {
        try (FileOutputStream out = new FileOutputStream(new File(game, ".online"))) {
            out.write(Integer.toString(choice).getBytes(StandardCharsets.ISO_8859_1));
        } catch (Exception ignored) {
        }
    }

    /** The provider file for the current choice, written into dir; null when online play is off. */
    static File providerFile(File game, File dir) {
        int choice = current(game);
        if (choice == OFF) return null;
        File f = new File(dir, "online-" + NAMES[choice].toLowerCase(java.util.Locale.ROOT) + ".json");
        String json = "{\n  \"schema\": 1,\n  \"provider\": \"" + NAMES[choice] + "\",\n  \"services\": { \"*\": \""
                + DOMAINS[choice] + "\" }\n}\n";
        try {
            dir.mkdirs();
            try (FileOutputStream out = new FileOutputStream(f)) { out.write(json.getBytes(StandardCharsets.UTF_8)); }
            return f;
        } catch (Exception e) {
            return null;
        }
    }
}
