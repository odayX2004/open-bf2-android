package io.github.sami16kazah.openbf2;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class GraphicsTest {
    public static void main(String[] args) throws Exception {
        Path state = Files.createTempDirectory("openbf2-graphics-test");
        try {
            Path profiles = state.resolve("OpenBF2/Profiles");
            Path missing = profiles.resolve("missing/Video.con");
            Path duplicates = profiles.resolve("duplicates/Video.con");
            Files.createDirectories(missing.getParent());
            Files.createDirectories(duplicates.getParent());
            Files.write(missing, Arrays.asList("VideoSettings.setTerrainQuality 3"), StandardCharsets.ISO_8859_1);
            Files.write(duplicates, Arrays.asList(
                    "VideoSettings.setViewDistanceScale 0.25",
                    "VideoSettings.setViewDistanceScale 2.0"), StandardCharsets.ISO_8859_1);

            String[] expected = {"0.75", "0.9", "1.0"};
            for (int preset = 0; preset < expected.length; preset++) {
                Graphics.applyToProfiles(state.toFile(), preset);
                for (Path video : Arrays.asList(missing, duplicates)) {
                    List<String> settings = Files.readAllLines(video, StandardCharsets.ISO_8859_1).stream()
                            .filter(line -> line.startsWith("VideoSettings.setViewDistanceScale "))
                            .collect(Collectors.toList());
                    if (!settings.equals(Arrays.asList("VideoSettings.setViewDistanceScale " + expected[preset])))
                        throw new AssertionError(video + " at preset " + preset + ": " + settings);
                }
            }
            System.out.println("all graphics preset checks passed");
        } finally {
            try (Stream<Path> paths = Files.walk(state)) {
                for (Path path : paths.sorted((left, right) -> right.compareTo(left)).collect(Collectors.toList()))
                    Files.delete(path);
            }
        }
    }
}
