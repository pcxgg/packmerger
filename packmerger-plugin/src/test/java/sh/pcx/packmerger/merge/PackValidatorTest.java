package sh.pcx.packmerger.merge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/** End-to-end validation of small zips, without a server. */
class PackValidatorTest {

    private static final PackValidator.Log SILENT = new PackValidator.Log() {
        @Override
        public void info(String message) {
        }

        @Override
        public void warning(String message) {
        }

        @Override
        public void error(String message) {
        }

        @Override
        public void debug(String message) {
        }
    };

    private static PackValidator validator(String mode, String mcVersion) {
        return validator(mode, mcVersion, null);
    }

    private static PackValidator validator(String mode, String mcVersion, VanillaAssetIndex vanilla) {
        return new PackValidator(new PackValidator.Settings() {
            @Override
            public VanillaAssetIndex vanillaAssets() {
                return vanilla;
            }

            @Override
            public String packFormatCheckMode() {
                return mode;
            }

            @Override
            public boolean detectOrphans() {
                return false;
            }

            @Override
            public int orphanReportLimit() {
                return 20;
            }

            @Override
            public String minecraftVersion() {
                return mcVersion;
            }
        }, SILENT);
    }

    private static File zip(File dir, String... entries) throws IOException {
        File file = new File(dir, "pack-" + System.nanoTime() + ".zip");
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(file))) {
            for (int i = 0; i < entries.length; i += 2) {
                zos.putNextEntry(new ZipEntry(entries[i]));
                zos.write(entries[i + 1].getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return file;
    }

    private static String mcmeta(int format) {
        return "{\"pack\":{\"pack_format\":" + format + ",\"description\":\"x\"}}";
    }

    // ------------------------------------------------------------------ pack-format-check

    @Test
    void warnMode_majorDrift_isAWarningNotAnError(@TempDir File tmp) throws IOException {
        // Format 34 (1.21) on a 26.3 server (format 97): the large gap a server upgrade leaves.
        PackValidator.ValidationResult r = validator("warn", "26.3").validate(zip(tmp, "pack.mcmeta", mcmeta(34)));

        assertEquals(0, r.errors(), r.messages().toString());
        assertEquals(1, r.warnings(), r.messages().toString());
        assertTrue(r.messages().get(0).startsWith("WARNING: pack format 34")
                && r.messages().get(0).contains("major drift"), r.messages().toString());
    }

    @Test
    void warnMode_minorDrift_isAWarning(@TempDir File tmp) throws IOException {
        PackValidator.ValidationResult r = validator("warn", "1.21.4").validate(zip(tmp, "pack.mcmeta", mcmeta(45)));

        assertEquals(0, r.errors());
        assertEquals(1, r.warnings());
    }

    @Test
    void errorMode_drift_isAnError(@TempDir File tmp) throws IOException {
        PackValidator.ValidationResult major = validator("error", "26.3").validate(zip(tmp, "pack.mcmeta", mcmeta(34)));
        PackValidator.ValidationResult minor = validator("error", "1.21.4").validate(zip(tmp, "pack.mcmeta", mcmeta(45)));

        assertEquals(1, major.errors(), major.messages().toString());
        assertEquals(1, minor.errors(), minor.messages().toString());
        assertTrue(major.messages().get(0).startsWith("ERROR:"));
    }

    @Test
    void offMode_andMatchingFormat_reportNothing(@TempDir File tmp) throws IOException {
        assertTrue(validator("off", "26.3").validate(zip(tmp, "pack.mcmeta", mcmeta(34))).messages().isEmpty());
        assertTrue(validator("error", "26.3").validate(zip(tmp, "pack.mcmeta", mcmeta(97))).messages().isEmpty());
        assertTrue(validator("error", "26.3").validate(zip(tmp, "pack.mcmeta",
                "{\"pack\":{\"min_format\":84,\"max_format\":97,\"description\":\"x\"}}")).messages().isEmpty());
    }

    @Test
    void unknownServerVersion_skipsTheCheck(@TempDir File tmp) throws IOException {
        PackValidator.ValidationResult r = validator("error", "99.1").validate(zip(tmp, "pack.mcmeta", mcmeta(34)));

        assertEquals(0, r.errors());
        assertEquals(0, r.warnings());
    }

    @Test
    void errorMode_withAnAssumedFormat_onlyWarns(@TempDir File tmp) throws IOException {
        // 1.21.12 is not in the table: the format of 1.21.11 (75) is assumed.
        PackValidator.ValidationResult r = validator("error", "1.21.12").validate(zip(tmp, "pack.mcmeta", mcmeta(34)));

        assertEquals(0, r.errors(), r.messages().toString());
        assertEquals(1, r.warnings());
        assertTrue(r.messages().get(0).contains("assumed from 1.21.11"), r.messages().toString());
    }

    // ------------------------------------------------------------------ pack.mcmeta shape

    @Test
    void nonObjectMcmeta_isAnErrorNotAnException(@TempDir File tmp) throws IOException {
        for (String content : List.of("[1, 2]", "\"just a string\"", "null", "42", "")) {
            PackValidator.ValidationResult r = validator("warn", "26.3").validate(zip(tmp, "pack.mcmeta", content));

            assertEquals(1, r.errors(), "content: " + content + " -> " + r.messages());
            assertTrue(r.messages().stream().anyMatch(m -> m.startsWith("ERROR: pack.mcmeta contains invalid JSON")),
                    r.messages().toString());
        }
    }

    @Test
    void mcmetaWithoutAFormat_andMissingMcmeta_areErrors(@TempDir File tmp) throws IOException {
        assertEquals(1, validator("warn", "26.3").validate(zip(tmp, "pack.mcmeta", "{\"pack\":{}}")).errors());
        assertEquals(1, validator("warn", "26.3").validate(zip(tmp, "pack.mcmeta", "{\"pack\":5}")).errors());
        assertEquals(1, validator("warn", "26.3").validate(zip(tmp, "assets/a/x.txt", "x")).errors());
    }

    // ------------------------------------------------------------------ references

    @Test
    void vanillaNamespaceReferences_doNotWarn(@TempDir File tmp) throws IOException {
        File pack = zip(tmp, "pack.mcmeta", mcmeta(97),
                "assets/minecraft/models/item/diamond_sword.json",
                "{\"parent\":\"item/handheld\",\"textures\":{\"layer0\":\"item/diamond_sword\","
                        + "\"layer1\":\"minecraft:item/stick\",\"particle\":\"#layer0\"}}",
                "assets/minecraft/blockstates/stone.json",
                "{\"variants\":{\"\":{\"model\":\"minecraft:block/stone\"}}}");

        PackValidator.ValidationResult r = validator("warn", "26.3").validate(pack);

        assertEquals(0, r.warnings(), "vanilla textures/models are not in the pack: " + r.messages());
        assertEquals(0, r.errors());
    }

    @Test
    void customNamespaceReferences_stillWarnWhenMissing(@TempDir File tmp) throws IOException {
        File pack = zip(tmp, "pack.mcmeta", mcmeta(97),
                "assets/myplugin/textures/item/ruby.png", "png",
                "assets/myplugin/models/item/ruby.json",
                "{\"textures\":{\"layer0\":\"myplugin:item/ruby\",\"layer1\":\"myplugin:item/rubyy\"}}",
                "assets/myplugin/blockstates/ore.json",
                "{\"variants\":{\"\":{\"model\":\"myplugin:block/missing\"}},"
                        + "\"multipart\":[{\"apply\":[{\"model\":\"myplugin:item/ruby\"}]}]}");

        PackValidator.ValidationResult r = validator("warn", "26.3").validate(pack);

        assertEquals(2, r.warnings(), r.messages().toString());
        assertTrue(r.messages().stream().anyMatch(m -> m.contains("missing texture: myplugin:item/rubyy")));
        assertTrue(r.messages().stream().anyMatch(m -> m.contains("missing model: myplugin:block/missing")));
    }

    @Test
    void invalidJson_isAWarning(@TempDir File tmp) throws IOException {
        File pack = zip(tmp, "pack.mcmeta", mcmeta(97), "assets/a/models/item/x.json", "{ nope");

        PackValidator.ValidationResult r = validator("warn", "26.3").validate(pack);

        assertEquals(0, r.errors());
        assertEquals(1, r.warnings());
        assertTrue(r.messages().get(0).startsWith("WARNING: Invalid JSON: assets/a/models/item/x.json"));
    }

    @Test
    void fontGlyphDefinedByTwoProviders_warns(@TempDir File tmp) throws IOException {
        File pack = zip(tmp, "pack.mcmeta", mcmeta(97), "assets/minecraft/font/default.json", """
                { "providers": [
                    { "type": "bitmap", "file": "a:font/a.png", "chars": ["\\uE000\\uE001"] },
                    { "type": "bitmap", "file": "b:font/b.png", "chars": ["\\uE001"] } ] }""");

        PackValidator.ValidationResult r = validator("warn", "26.3").validate(pack);

        assertEquals(1, r.warnings(), r.messages().toString());
        assertTrue(r.messages().get(0).contains("U+E001") && r.messages().get(0).contains("default.json"),
                r.messages().toString());
    }

    @Test
    void missingFile_isAnError(@TempDir File tmp) {
        assertEquals(1, validator("warn", "26.3").validate(new File(tmp, "nope.zip")).errors());
    }

    // ------------------------------------------------------------------ vanilla asset index

    @Test
    void vanillaIndexReportsMinecraftTyposOnlyWhenPresent(@TempDir File tmp) throws IOException {
        File pack = zip(tmp, "pack.mcmeta", mcmeta(46),
                "assets/x/models/block/a.json", "{\"textures\":{\"all\":\"minecraft:block/stone\","
                        + "\"side\":\"minecraft:block/stnoe\"}}",
                "assets/x/blockstates/a.json", "{\"variants\":{\"\":{\"model\":\"minecraft:block/cube_al\"}}}");
        PackValidator.ValidationResult without = validator("off", "1.21.4").validate(pack);
        assertEquals(0, without.warnings(), without.messages().toString());

        PackValidator.ValidationResult with = validator("off", "1.21.4", VanillaAssetsTest.index()).validate(pack);
        assertEquals(2, with.warnings(), with.messages().toString());
        assertTrue(with.messages().stream().anyMatch(m -> m.contains("minecraft:block/stnoe")));
        assertTrue(with.messages().stream().anyMatch(m -> m.contains("minecraft:block/cube_al")));
        assertEquals(0, with.errors());
    }
}
