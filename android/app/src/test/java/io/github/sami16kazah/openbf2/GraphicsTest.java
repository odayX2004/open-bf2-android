package io.github.sami16kazah.openbf2;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

public final class GraphicsTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("graphics").toFile();
        File profile = new File(root, "OpenBF2/Profiles/default");
        check(profile.mkdirs(), "create profile");
        File video = new File(profile, "Video.con");
        Files.write(video.toPath(), "VideoSettings.setTextureQuality 3\n# keep me\n".getBytes(StandardCharsets.ISO_8859_1));
        Graphics.applyToProfiles(root, 0);
        assertViewDistance(video, "0.75", 1, "Low inserts missing setting");
        Graphics.applyToProfiles(root, 0);
        assertViewDistance(video, "0.75", 1, "Low remains idempotent");

        Files.write(video.toPath(), ("VideoSettings.setViewDistanceScale 0.2\n"
                + "VideoSettings.setViewDistanceScale 0.3\n").getBytes(StandardCharsets.ISO_8859_1));
        Graphics.applyToProfiles(root, 1);
        assertViewDistance(video, "0.9", 1, "Medium replaces duplicate settings");
        Graphics.applyToProfiles(root, 2);
        assertViewDistance(video, "1", 1, "High sets exact value");
        System.out.println("all " + checks + " graphics checks passed");
    }

    private static void assertViewDistance(File video, String expected, int count, String what) throws Exception {
        List<String> lines = Files.readAllLines(video.toPath(), StandardCharsets.ISO_8859_1);
        int found = 0;
        for (String line : lines) {
            if (line.startsWith("VideoSettings.setViewDistanceScale ")) {
                found++;
                check(line.equals("VideoSettings.setViewDistanceScale " + expected), what + " value");
            }
        }
        check(found == count, what + " count: expected " + count + ", got " + found);
    }

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError(what);
    }
}
