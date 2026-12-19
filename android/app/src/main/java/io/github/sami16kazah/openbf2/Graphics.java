package io.github.sami16kazah.openbf2;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

import android.util.Log;

/**
 * The launcher's graphics quality: BF2's Low / Medium / High video presets, with texture detail to match.
 * The phone's GPU has no S3TC, so textures are unpacked on load; at full size a large level's textures
 * do not fit in a phone's memory (Android ends the game without a crash report). Medium loads them at
 * half size (a quarter of the memory), Low at a quarter.
 * <ul>
 * <li>BF2_SKIP_MIP_LEVELS: the skipped mip levels (2 / 1 / 0), the engine's GSSkipMipLevels.</li>
 * <li>BF2_VIDEO_SCHEME: the preset a new profile starts with.</li>
 * <li>Profiles that exist already get the preset's rows in their Video.con.</li>
 * </ul>
 */
final class Graphics {
    static final String[] NAMES = {"Low", "Medium", "High"};
    static final int DEFAULT = 1;

    private static final String[] ROWS = {"TerrainQuality", "GeometryQuality", "LightingQuality",
            "DynamicLightingQuality", "DynamicShadowsQuality", "EffectsQuality", "TextureQuality", "TextureFilteringQuality"};
    // the engine's presets (VideoOptions applyQualityPreset); dynamic shadows stay off below High
    private static final int[][] VALUES = {
            {1, 1, 1, 0, 0, 1, 1, 1},
            {2, 2, 2, 2, 0, 2, 2, 2},
            {3, 3, 3, 3, 3, 3, 3, 3},
    };
    private static final String[] VIEW_DISTANCE = {"0.75", "0.9", "1.0"};

    private Graphics() {}

    private static File marker(File game) { return new File(game, ".graphics"); }

    static int current(File game) {
        try (FileInputStream in = new FileInputStream(marker(game))) {
            int c = in.read() - '0';
            if (c >= 0 && c < NAMES.length) return c;
        } catch (Exception ignored) {
        }
        return DEFAULT;
    }

    static void set(File game, int preset) {
        try (FileOutputStream out = new FileOutputStream(marker(game))) {
            out.write('0' + preset);
        } catch (Exception ignored) {
        }
    }

    static String skipMipLevels(int preset) { return Integer.toString(2 - preset); }

    /** Every profile under state/OpenBF2/Profiles takes the preset (rows not named here stay). */
    static void applyToProfiles(File state, int preset) {
        File[] profiles = new File(state, "OpenBF2/Profiles").listFiles();
        if (profiles == null) return;
        for (File profile : profiles) {
            File con = new File(profile, "Video.con");
            if (!con.isFile()) continue;
            try {
                List<String> lines = new ArrayList<>();
                try (java.io.BufferedReader in = new java.io.BufferedReader(
                        new java.io.InputStreamReader(new FileInputStream(con), "ISO-8859-1"))) {
                    for (String line; (line = in.readLine()) != null; ) lines.add(line);
                }
                StringBuilder out = new StringBuilder();
                boolean viewDistanceWritten = false;
                for (String line : lines) {
                    String trimmed = line.trim();
                    String name = trimmed.isEmpty() ? "" : trimmed.split("\\s+")[0];
                    for (int i = 0; i < ROWS.length; i++)
                        if (name.equalsIgnoreCase("VideoSettings.set" + ROWS[i])) line = "VideoSettings.set" + ROWS[i] + " " + VALUES[preset][i];
                    if (name.equalsIgnoreCase("VideoSettings.setVideoOptionScheme")) line = "VideoSettings.setVideoOptionScheme " + preset;
                    if (name.equalsIgnoreCase("VideoSettings.setViewDistanceScale")) {
                        if (viewDistanceWritten) continue;
                        line = "VideoSettings.setViewDistanceScale " + VIEW_DISTANCE[preset];
                        viewDistanceWritten = true;
                    }
                    if (name.equalsIgnoreCase("VideoSettings.setAntialiasing")) line = "VideoSettings.setAntialiasing Off";
                    out.append(line).append('\n');   // the engine writes its profiles with \n
                }
                if (!viewDistanceWritten)
                    out.append("VideoSettings.setViewDistanceScale ").append(VIEW_DISTANCE[preset]).append('\n');
                try (FileOutputStream w = new FileOutputStream(con)) {
                    w.write(out.toString().getBytes("ISO-8859-1"));
                }
            } catch (Exception e) {
                Log.e("OpenBF2", "Failed to apply graphics preset to " + con, e);
            }
        }
    }
}
