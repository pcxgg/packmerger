package sh.pcx.packmerger;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Every version in gradle/libs.versions.toml is pinned: no floating {@code -SNAPSHOT}
 * (the 1.21.4 compile APIs use their final timestamped snapshot builds), no dynamic ranges.
 */
class VersionCatalogPinsTest {

    private static final Pattern VERSION = Pattern.compile("^([A-Za-z0-9-]+)\\s*=\\s*\"([^\"]*)\"");

    @Test
    void everyCatalogVersionIsPinned() throws IOException {
        List<String> lines = Files.readAllLines(catalog());
        List<String> versions = new ArrayList<>();
        boolean inVersions = false;
        for (String line : lines) {
            String trimmed = line.strip();
            if (trimmed.startsWith("[")) inVersions = trimmed.equals("[versions]");
            if (!inVersions) continue;
            Matcher m = VERSION.matcher(trimmed);
            if (!m.find()) continue;
            String name = m.group(1);
            String version = m.group(2);
            versions.add(name);
            assertFalse(version.endsWith("-SNAPSHOT"), name + " floats: " + version);
            assertFalse(version.contains("+") || version.startsWith("latest.")
                    || version.startsWith("[") || version.startsWith("("), name + " is dynamic: " + version);
        }
        assertTrue(versions.contains("paper") && versions.contains("spigot"), "parsed " + versions);
    }

    @Test
    void compileApisArePinnedTo1214() throws IOException {
        String text = Files.readString(catalog());
        assertTrue(Pattern.compile("(?m)^paper = \"1\\.21\\.4-R0\\.1-\\d{8}\\.\\d{6}-\\d+\"").matcher(text).find());
        assertTrue(Pattern.compile("(?m)^spigot = \"1\\.21\\.4-R0\\.1-\\d{8}\\.\\d{6}-\\d+\"").matcher(text).find());
    }

    private static Path catalog() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            Path candidate = dir.resolve("gradle/libs.versions.toml");
            if (Files.isRegularFile(candidate)) return candidate;
            dir = dir.getParent();
        }
        throw new AssertionError("gradle/libs.versions.toml not found above " + Path.of("").toAbsolutePath());
    }
}
