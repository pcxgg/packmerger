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
        boolean offline;

        FakeMojang() throws Exception {
            jar = clientJar();
            jarSha1 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(jar));
        }

        @Override
        public java.io.InputStream open(URI uri) throws IOException {
            requests.add(uri.toString());
            if (offline) throw new IOException("connect timed out");
            String body = switch (uri.getPath()) {
                case "/manifest.json" -> "{\"versions\":[{\"id\":\"1.21.3\",\"url\":\"https://meta.test/old.json\"},"
                        + "{\"id\":\"1.21.4\",\"url\":\"https://meta.test/1.21.4.json\"}]}";
                case "/1.21.4.json" -> "{\"downloads\":{\"client\":{\"sha1\":\"" + jarSha1
                        + "\",\"url\":\"https://files.test/client.jar\"}}}";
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
        assertEquals(3, mojang.requests.size());
        assertTrue(assets.cacheFile("1.21.4").isFile());
        assertTrue(assets.describe("1.21.4").contains("4 files"));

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
}
