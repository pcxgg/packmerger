package sh.pcx.packmerger.commands;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReportCacheTest {

    @Test
    void servesTheReportOnlyWhileTheMergedPackIsUnchanged(@TempDir Path dir) throws Exception {
        File output = dir.resolve("merged-pack.zip").toFile();
        Files.write(output.toPath(), new byte[] {1, 2, 3});
        ReportCache cache = new ReportCache();
        assertNull(cache.get(output), "nothing run yet");

        cache.put(output, List.of("a", "b"));
        assertEquals(List.of("a", "b"), cache.get(output));

        // A new merge rewrites the output.
        Files.write(output.toPath(), new byte[] {1, 2, 3, 4});
        assertNull(cache.get(output), "the report of the previous merge is not served");

        cache.put(output, List.of("c"));
        Files.write(output.toPath(), new byte[] {9, 9, 9, 9}); // same size, new content
        output.setLastModified(output.lastModified() + 5_000);
        assertNull(cache.get(output));

        cache.put(output, List.of("d"));
        Files.delete(output.toPath());
        assertNull(cache.get(output), "no merged pack");
    }
}
