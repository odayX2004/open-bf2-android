package io.github.sami16kazah.openbf2;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;

/**
 * The CD keys the engine answers a server's challenge with. BF2 reads them from the registry, which on
 * Linux and Android is the text file Registry.con in the client data folder (XDG_DATA_HOME/OpenBF2);
 * without one the client leaves every server right after connecting (GameClient::handleChallenge,
 * disconnect reason 7). A LAN server accepts any key, so each install makes its own random keys once
 * (different keys, so two phones can join the same game). Lines already in the file are kept.
 */
final class CdKeys {
    private static final String ROOT = "HKEY_LOCAL_MACHINE\\SOFTWARE\\Electronic Arts\\EA Games\\";
    private static final String[] PRODUCTS = {"Battlefield 2", "Battlefield 2 Special Forces"};
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";

    static void ensure(File dataDir) {
        try {
            File file = new File(dataDir, "Registry.con");
            String text = file.exists() ? new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8) : "";
            StringBuilder add = new StringBuilder();
            SecureRandom random = new SecureRandom();
            for (String product : PRODUCTS) {
                String name = ROOT + product + "\\ergc";
                if (text.toLowerCase().contains(name.toLowerCase())) continue;
                add.append(name).append(" = ").append(key(random)).append('\n');
            }
            if (add.length() == 0) return;
            if (!dataDir.isDirectory() && !dataDir.mkdirs()) return;
            if (!text.isEmpty() && !text.endsWith("\n")) add.insert(0, '\n');
            try (FileOutputStream out = new FileOutputStream(file, true)) {
                out.write(add.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
            // no key: joining another server stays unavailable, everything else works
        }
    }

    private static String key(SecureRandom random) {
        StringBuilder b = new StringBuilder();
        for (int group = 0; group < 5; group++) {
            if (group > 0) b.append('-');
            for (int i = 0; i < 4; i++) b.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return b.toString();
    }

    private CdKeys() {}
}
