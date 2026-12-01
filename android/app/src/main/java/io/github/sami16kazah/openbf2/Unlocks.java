package io.github.sami16kazah.openbf2;

import java.io.File;
import java.io.FileOutputStream;

/**
 * All weapon unlocks (each kit's second weapon, the expansion's included) in the games the phone hosts:
 * singleplayer, co-op and LAN. The engine's unlock-all mode is switched on with BF2_UNLOCK_ALL=1 (set by
 * {@link GameActivity}); the game files stay untouched. The choice is kept as a marker in the game folder.
 */
final class Unlocks {
    private static File marker(File game) { return new File(game, ".unlock-all"); }
    private static File chosen(File game) { return new File(game, ".unlocks-chosen"); }

    /** On unless the player switched it off (on by default after an import). */
    static boolean enabled(File game) {
        return !chosen(game).exists() || marker(game).exists();
    }

    static void set(File game, boolean on) {
        try {
            new FileOutputStream(chosen(game)).close();
            if (on) new FileOutputStream(marker(game)).close();
            else marker(game).delete();
        } catch (Exception ignored) {
        }
    }

    private Unlocks() {}
}
