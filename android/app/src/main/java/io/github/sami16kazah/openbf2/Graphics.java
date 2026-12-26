package io.github.sami16kazah.openbf2;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

import android.util.Log;

/**
 * The launcher's graphics quality: BF2's Low / Medium / High video presets, with texture detail to match,
 * a Very low preset for older phones, and the frame rate limit.
 * The phone's GPU has no S3TC, so textures are unpacked on load; at full size a large level's textures
 * do not fit in a phone's memory (Android ends the game without a crash report). Medium loads them at
 * half size (a quarter of the memory), Low at a quarter, Very low at an eighth.
 * <ul>
 * <li>BF2_SKIP_MIP_LEVELS: the skipped mip levels (3 / 2 / 1 / 0), the engine's GSSkipMipLevels.</li>
 * <li>BF2_VIDEO_SCHEME: the preset a new profile starts with (the engine's Low / Medium / High).</li>
 * <li>BF2_VIEW_DISTANCE: that preset's view distance for a new profile.</li>
 * <li>Profiles that exist already get the preset's rows in their Video.con.</li>
 * <li>Very low also draws the frame at 540 lines instead of 720 (the back buffer is scaled to the screen).</li>
 * <li>BF2_FPS_CAP: frames a second at most (0 = no limit), the engine's lockFps.</li>
 * </ul>
 */
final class Graphics {
    // stored indices stay 0 Low, 1 Medium, 2 High (older launchers' .graphics files); 3 Very low came later
    static final String[] NAMES = {"Low", "Medium", "High", "Very low"};
    static final int DEFAULT = 1;
    /** The launcher's order: Very low first. */
    static final int[] SHOWN = {3, 0, 1, 2};

    private static final String[] ROWS = {"TerrainQuality", "GeometryQuality", "LightingQuality",
            "DynamicLightingQuality", "DynamicShadowsQuality", "EffectsQuality", "TextureQuality", "TextureFilteringQuality"};
    // the engine's presets (VideoOptions applyQualityPreset); dynamic shadows stay off below High
    private static final int[][] VALUES = {
            {1, 1, 1, 0, 0, 1, 1, 1},
            {2, 2, 2, 2, 0, 2, 2, 2},
            {3, 3, 3, 3, 3, 3, 3, 3},
            {1, 1, 1, 0, 0, 1, 1, 1}, // Very low: the game's lowest of every row, as Low
    };
    private static final String[] VIEW_DISTANCE = {"0.75", "0.9", "1.0", "0.5"};
    private static final int[] SKIP_MIP_LEVELS = {2, 1, 0, 3};
    // VideoSettings.setVideoOptionScheme: the game's own Low / Medium / High
    private static final int[] SCHEME = {0, 1, 2, 0};
    private static final int[] RENDER_LINES = {720, 720, 720, 540};

    /** The frame rate limit's choices, frames a second (0 = no limit), and their names. */
    static final int[] FPS_CAPS = {30, 45, 60, 90, 120, 0};
    static final String[] FPS_NAMES = {"30 fps", "45 fps", "60 fps", "90 fps", "120 fps", "Off (no limit, runs hotter)"};
    static final int DEFAULT_FPS_CAP = 60;

    private Graphics() {}

    private static File marker(File game) { return new File(game, ".graphics"); }
    private static File fpsMarker(File game) { return new File(game, ".fps-cap"); }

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

    /** A preset's radio button label. */
    static String shownName(int preset) { return NAMES[preset] + (preset == 3 ? " (older phones)" : ""); }

    static int fpsCap(File game) {
        try (FileInputStream in = new FileInputStream(fpsMarker(game))) {
            byte[] b = new byte[8];
            int n = in.read(b);
            int v = Integer.parseInt(new String(b, 0, Math.max(0, n), "US-ASCII").trim());
            for (int cap : FPS_CAPS) if (cap == v) return v;
        } catch (Exception ignored) {
        }
        return DEFAULT_FPS_CAP;
    }

    static void setFpsCap(File game, int cap) {
        try (FileOutputStream out = new FileOutputStream(fpsMarker(game))) {
            out.write(Integer.toString(cap).getBytes("US-ASCII"));
        } catch (Exception ignored) {
        }
    }

    static String skipMipLevels(int preset) { return Integer.toString(SKIP_MIP_LEVELS[preset]); }

    static int scheme(int preset) { return SCHEME[preset]; }

    static String viewDistance(int preset) { return VIEW_DISTANCE[preset]; }

    /** The lines the frame is drawn at (at most; a smaller screen keeps its own). */
    static int renderLines(int preset) { return RENDER_LINES[preset]; }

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
                    if (name.equalsIgnoreCase("VideoSettings.setVideoOptionScheme")) line = "VideoSettings.setVideoOptionScheme " + SCHEME[preset];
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
