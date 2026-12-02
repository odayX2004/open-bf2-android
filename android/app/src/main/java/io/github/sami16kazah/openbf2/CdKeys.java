package io.github.sami16kazah.openbf2;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The CD keys the engine answers a server's challenge with. BF2 reads them from the registry, which on
 * Linux and Android is the text file Registry.con in the client data folder (XDG_DATA_HOME/OpenBF2);
 * without one the client leaves every server right after connecting (GameClient::handleChallenge,
 * disconnect reason 7). A LAN server accepts any key, so each install makes its own random keys once
 * (different keys, so two phones can join the same game). The player can enter their own key in the
 * launcher instead (servers that check keys need a real one); it stays in the app's private files.
 */
final class CdKeys {
    static final String[] PRODUCTS = {"Battlefield 2", "Battlefield 2 Special Forces"};
    private static final String ROOT = "HKEY_LOCAL_MACHINE\\SOFTWARE\\Electronic Arts\\EA Games\\";
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";

    static File dataDir(File filesDir) { return new File(filesDir, "state/OpenBF2"); }

    private static File file(File dataDir) { return new File(dataDir, "Registry.con"); }

    private static File ownMarker(File dataDir, int product) { return new File(dataDir, ".cdkey-own-" + product); }

    private static String name(int product) { return ROOT + PRODUCTS[product] + "\\ergc"; }

    /** A random key for every product that has none yet. */
    static void ensure(File dataDir) {
        for (int i = 0; i < PRODUCTS.length; i++)
            if (get(dataDir, i) == null) write(dataDir, i, random());
    }

    /** The player's own key for this product, or null while the app's random key is used. */
    static String own(File dataDir, int product) {
        return ownMarker(dataDir, product).exists() ? get(dataDir, product) : null;
    }

    /** The key in use for this product, or null. */
    static String get(File dataDir, int product) {
        String prefix = name(product).toLowerCase(Locale.ROOT);
        for (String line : lines(dataDir)) {
            int eq = line.indexOf('=');
            if (eq > 0 && line.substring(0, eq).trim().toLowerCase(Locale.ROOT).equals(prefix)) {
                String value = line.substring(eq + 1).trim();
                return value.isEmpty() ? null : value;
            }
        }
        return null;
    }

    /** The key as BF2 stores it: 20 letters and digits, upper case, without dashes; null when the text is
     *  not a key of that shape. */
    static String normalize(String text) {
        String k = text.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
        return k.matches("[A-Z0-9]{20}") ? k : null;
    }

    /** Sets the player's own key (an already normalized one), or goes back to a random key for null. */
    static boolean setOwn(File dataDir, int product, String key) {
        try {
            if (key == null) {
                ownMarker(dataDir, product).delete();
                return write(dataDir, product, random());
            }
            if (!write(dataDir, product, key)) return false;
            new FileOutputStream(ownMarker(dataDir, product)).close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static List<String> lines(File dataDir) {
        List<String> out = new ArrayList<>();
        try {
            File f = file(dataDir);
            if (f.exists())
                for (String line : new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).split("\n", -1))
                    if (!line.isEmpty()) out.add(line.replace("\r", ""));
        } catch (Exception ignored) {
        }
        return out;
    }

    /** Replaces this product's line (or adds it), keeping every other line. */
    private static boolean write(File dataDir, int product, String key) {
        try {
            if (!dataDir.isDirectory() && !dataDir.mkdirs()) return false;
            String prefix = name(product).toLowerCase(Locale.ROOT);
            StringBuilder text = new StringBuilder();
            boolean done = false;
            for (String line : lines(dataDir)) {
                int eq = line.indexOf('=');
                if (eq > 0 && line.substring(0, eq).trim().toLowerCase(Locale.ROOT).equals(prefix)) {
                    if (done) continue;
                    line = name(product) + " = " + key;
                    done = true;
                }
                text.append(line).append('\n');
            }
            if (!done) text.append(name(product)).append(" = ").append(key).append('\n');
            File f = file(dataDir), tmp = new File(dataDir, "Registry.con.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(text.toString().getBytes(StandardCharsets.UTF_8));
            }
            return tmp.renameTo(f);
        } catch (Exception e) {
            return false;
        }
    }

    private static String random() {
        SecureRandom random = new SecureRandom();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 20; i++) b.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        return b.toString();
    }

    private CdKeys() {}
}
