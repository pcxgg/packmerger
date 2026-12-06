package sh.pcx.packmerger.merge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class VanillaAssetsTest {

    static final String BLOCKS_ATLAS = "{\"sources\":[{\"type\":\"directory\",\"source\":\"block\",\"prefix\":\"block/\"},"
            + "{\"type\":\"single\",\"resource\":\"entity/bell/bell_body\"}]}";

    /** A tiny stand-in for the client jar. */
    static byte[] clientJar() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bytes)) {
            for (Map.Entry<String, String> e : Map.of(
                    "net/minecraft/Main.class", "code",
                    "assets/minecraft/textures/block/stone.png", "png",
                    "assets/minecraft/models/item/generated.json", "{}",
                    "assets/minecraft/models/block/cube_all.json", "{}",
                    "assets/minecraft/atlases/blocks.json", BLOCKS_ATLAS,
                    "data/minecraft/recipe/x.json", "{}").entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    static VanillaAssetIndex index() throws IOException {
        return VanillaAssetIndex.fromClientJar(new ByteArrayInputStream(clientJar()), "1.21.4");
    }

    /** The objects of a version asset index, in the shape of Mojang's (checked against 26.3's, id 34). */
    static final String ASSET_INDEX = "{\"objects\":{"
            + "\"minecraft/sounds.json\":{\"hash\":\"aa\",\"size\":1},"
            + "\"minecraft/sounds/ambient/cave/cave1.ogg\":{\"hash\":\"bb\",\"size\":2},"
            + "\"icons/icon_16x16.png\":{\"hash\":\"cc\",\"size\":3}}}";

    /** {@link #index()} plus the asset index objects (sounds). */
    static VanillaAssetIndex indexWithSounds() throws IOException {
        return index().withAssetObjects(VanillaAssetIndex.assetObjectKeys(
                new ByteArrayInputStream(ASSET_INDEX.getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void assetObjectsAddTheSoundsUnderAssetsMinecraft() throws IOException {
        VanillaAssetIndex index = indexWithSounds();
        assertTrue(index.hasAssetObjects());
        assertFalse(index().hasAssetObjects());
        assertTrue(index.contains("assets/minecraft/sounds/ambient/cave/cave1.ogg"));
        assertTrue(index.contains("assets/minecraft/textures/block/stone.png"), "the jar's files are kept");
        assertFalse(index.contains("assets/icons/icon_16x16.png"), "only the minecraft namespace");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        index.write(out);
        VanillaAssetIndex read = VanillaAssetIndex.read(new ByteArrayInputStream(out.toByteArray()));
        assertTrue(read.hasAssetObjects());
        assertTrue(read.contains("assets/minecraft/sounds/ambient/cave/cave1.ogg"));
    }

    private static final VanillaAssets.Log SILENT = new VanillaAssets.Log() {
        @Override
        public void info(String message) {
        }

        @Override
        public void warning(String message) {
        }
    };

    @Test
    void indexListsOnlyVanillaAssetsAndKeepsAtlases() throws IOException {
        VanillaAssetIndex index = index();
        assertTrue(index.contains("assets/minecraft/textures/block/stone.png"));
        assertFalse(index.contains("net/minecraft/Main.class"));
        assertFalse(index.contains("data/minecraft/recipe/x.json"));
        assertEquals(4, index.size());
        assertEquals(2, index.atlasSources("blocks").size());
        assertNull(index.atlasSources("items"));
    }

    @Test
    void indexRoundTrips() throws IOException {
        VanillaAssetIndex index = index();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        index.write(out);
        VanillaAssetIndex read = VanillaAssetIndex.read(new ByteArrayInputStream(out.toByteArray()));
        assertEquals("1.21.4", read.version());
        assertEquals(index.size(), read.size());
        assertTrue(read.contains("assets/minecraft/models/item/generated.json"));
        assertEquals(index.atlasSources("blocks"), read.atlasSources("blocks"));
        assertThrows(IOException.class, () -> VanillaAssetIndex.read(
                new ByteArrayInputStream("something else\n".getBytes(StandardCharsets.UTF_8))));
    }

    /** Serves a manifest, a version JSON and the jar; records every request. */
    static final class FakeMojang implements VanillaAssets.Fetcher {
        final List<String> requests = new ArrayList<>();
        final byte[] jar;
        String jarSha1;
        String assetIndexSha1;
        boolean offline;
        boolean noAssetIndex;

        FakeMojang() throws Exception {
            jar = clientJar();
            jarSha1 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(jar));
            assetIndexSha1 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1")
                    .digest(ASSET_INDEX.getBytes(StandardCharsets.UTF_8)));
        }

        @Override
        public java.io.InputStream open(URI uri) throws IOException {
            requests.add(uri.toString());
            if (offline) throw new IOException("connect timed out");
            String body = switch (uri.getPath()) {
                case "/manifest.json" -> "{\"versions\":[{\"id\":\"1.21.3\",\"url\":\"https://meta.test/old.json\"},"
                        + "{\"id\":\"1.21.4\",\"url\":\"https://meta.test/1.21.4.json\"}]}";
                case "/1.21.4.json" -> "{\"downloads\":{\"client\":{\"sha1\":\"" + jarSha1
                        + "\",\"url\":\"https://files.test/client.jar\"}}"
                        + (noAssetIndex ? "" : ",\"assetIndex\":{\"id\":\"19\",\"sha1\":\"" + assetIndexSha1
                        + "\",\"url\":\"https://meta.test/indexes/19.json\"}") + "}";
                case "/indexes/19.json" -> ASSET_INDEX;
                case "/client.jar" -> null;
                default -> throw new IOException("404 " + uri);
            };
            return new ByteArrayInputStream(body == null ? jar : body.getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test
    void buildsFromTheManifestThenUsesTheCache(@TempDir File cache) throws Exception {
        FakeMojang mojang = new FakeMojang();
        VanillaAssets assets = new VanillaAssets(cache, mojang, SILENT);
        assertNull(assets.current("1.21.4"));
        VanillaAssetIndex index = assets.load("1.21.4", "https://meta.test/manifest.json");
        assertNotNull(index);
        assertSame(index, assets.current("1.21.4"));
        assertNull(assets.current("1.21.5"));
        assertEquals(4, mojang.requests.size(), "manifest, version JSON, client jar, asset index");
        assertTrue(assets.cacheFile("1.21.4").isFile());
        assertTrue(index.hasAssetObjects());
        assertTrue(index.contains("assets/minecraft/sounds/ambient/cave/cave1.ogg"));
        assertTrue(assets.describe("1.21.4").contains("6 files"), assets.describe("1.21.4"));

        FakeMojang offline = new FakeMojang();
        offline.offline = true;
        VanillaAssets restarted = new VanillaAssets(cache, offline, SILENT);
        VanillaAssetIndex cached = restarted.load("1.21.4", "https://meta.test/manifest.json");
        assertNotNull(cached);
        assertTrue(offline.requests.isEmpty());
        assertTrue(cached.contains("assets/minecraft/textures/block/stone.png"));
    }

    @Test
    void offlineGivesNullAndARetryLater(@TempDir File cache) throws Exception {
        FakeMojang mojang = new FakeMojang();
        mojang.offline = true;
        VanillaAssets assets = new VanillaAssets(cache, mojang, SILENT);
        assertNull(assets.load("1.21.4", "https://meta.test/manifest.json"));
        assertEquals("connect timed out", assets.failure());
        assertTrue(assets.describe("1.21.4").contains("connect timed out"));

        mojang.offline = false;
        assertNotNull(assets.ensure("1.21.4", "https://meta.test/manifest.json", Runnable::run).get());
        assertNull(assets.failure());
    }

    @Test
    void wrongJarHashIsRejected(@TempDir File cache) throws Exception {
        FakeMojang mojang = new FakeMojang();
        mojang.jarSha1 = "0".repeat(40);
        VanillaAssets assets = new VanillaAssets(cache, mojang, SILENT);
        assertNull(assets.load("1.21.4", "https://meta.test/manifest.json"));
        assertTrue(assets.failure().contains("SHA-1 mismatch"));
        assertFalse(assets.cacheFile("1.21.4").exists());
    }

    @Test
    void unknownVersionIsAFailure(@TempDir File cache) throws Exception {
        VanillaAssets assets = new VanillaAssets(cache, new FakeMojang(), SILENT);
        assertNull(assets.load("99.1", "https://meta.test/manifest.json"));
        assertTrue(assets.failure().contains("not in the version manifest"));
    }

    @Test
    void cacheFileNameIsSafe(@TempDir File cache) {
        VanillaAssets assets = new VanillaAssets(cache, uri -> null, SILENT);
        assertEquals(".._.._x.idx.gz", assets.cacheFile("../../x").getName());
        assertEquals(cache, assets.cacheFile("../../x").getParentFile());
    }

    @Test
    void withoutAnAssetIndexTheJarIndexIsStillUsed(@TempDir File cache) throws Exception {
        FakeMojang mojang = new FakeMojang();
        mojang.noAssetIndex = true;
        VanillaAssetIndex index = new VanillaAssets(cache, mojang, SILENT).load("1.21.4", "https://meta.test/manifest.json");
        assertNotNull(index);
        assertFalse(index.hasAssetObjects());
    }

    @Test
    void aWrongAssetIndexHashLeavesTheSoundsOut(@TempDir File cache) throws Exception {
        FakeMojang mojang = new FakeMojang();
        mojang.assetIndexSha1 = "0".repeat(40);
        List<String> warnings = new ArrayList<>();
        VanillaAssets assets = new VanillaAssets(cache, mojang, new VanillaAssets.Log() {
            @Override public void info(String message) { }
            @Override public void warning(String message) { warnings.add(message); }
        });
        VanillaAssetIndex index = assets.load("1.21.4", "https://meta.test/manifest.json");
        assertNotNull(index);
        assertFalse(index.hasAssetObjects());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("asset index SHA-1 mismatch")), warnings.toString());
    }

    @Test
    void anIndexCachedWithoutSoundsGetsThem(@TempDir File cache) throws Exception {
        FakeMojang mojang = new FakeMojang();
        VanillaAssets assets = new VanillaAssets(cache, mojang, SILENT);
        // An index cached by an earlier version (no sound list).
        cache.mkdirs();
        try (java.io.OutputStream out = new java.util.zip.GZIPOutputStream(
                java.nio.file.Files.newOutputStream(assets.cacheFile("1.21.4").toPath()))) {
            index().write(out);
        }
        VanillaAssetIndex loaded = assets.load("1.21.4", "https://meta.test/manifest.json");
        assertTrue(loaded.hasAssetObjects());
        assertFalse(mojang.requests.contains("https://files.test/client.jar"), "the jar is not downloaded again");

        FakeMojang offline = new FakeMojang();
        offline.offline = true;
        VanillaAssetIndex again = new VanillaAssets(cache, offline, SILENT).load("1.21.4", "https://meta.test/manifest.json");
        assertTrue(again.hasAssetObjects(), "the upgraded index was cached");
        assertTrue(offline.requests.isEmpty());
    }
}
