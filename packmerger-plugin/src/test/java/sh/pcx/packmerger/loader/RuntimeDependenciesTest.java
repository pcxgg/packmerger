package sh.pcx.packmerger.loader;

import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The generated download list the loader fetches for the S3 provider: one entry per
 * artifact, each with a SHA-256, and MinIO at the version the catalog declares.
 */
class RuntimeDependenciesTest {

    @Test
    void everyEntryHasCoordinatesAndASha256() {
        assertTrue(RuntimeDependencies.DEPENDENCIES.length > 0);
        for (String[] dep : RuntimeDependencies.DEPENDENCIES) {
            assertEquals(4, dep.length, String.join(":", dep));
            for (int i = 0; i < 3; i++) {
                assertFalse(dep[i].isBlank(), String.join(":", dep));
            }
            assertFalse(dep[2].endsWith("-SNAPSHOT"), "snapshot in the download list: " + dep[1]);
            assertEquals(32, Base64.getDecoder().decode(dep[3]).length,
                    "not a base64 SHA-256: " + dep[0] + ":" + dep[1]);
        }
    }

    @Test
    void eachArtifactIsListedOnce() {
        Set<String> seen = new HashSet<>();
        for (String[] dep : RuntimeDependencies.DEPENDENCIES) {
            assertTrue(seen.add(dep[0] + ":" + dep[1]), "listed twice: " + dep[0] + ":" + dep[1]);
        }
    }

    @Test
    void minioIsTheCatalogVersion() {
        String expected = System.getProperty("packmerger.test.minioVersion");
        assertNotNull(expected, "the test task passes the catalog's MinIO version");
        String listed = null;
        for (String[] dep : RuntimeDependencies.DEPENDENCIES) {
            if (dep[0].equals("io.minio") && dep[1].equals("minio")) listed = dep[2];
        }
        assertEquals(expected, listed);
    }
}
