package sh.pcx.packmerger.bedrock;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class ZipEntryMapTest {

    @TempDir
    Path tmp;

    private static final byte[] MARKER = "UNRELATED-ENTRY-DATA-0123456789".getBytes(StandardCharsets.US_ASCII);

    /** A merged pack with one convertible item and a large unrelated entry whose data is corrupt. */
    private Path packWithCorruptUnrelatedEntry() throws IOException {
        TestPacks pack = new TestPacks()
                .json("assets/minecraft/items/paper.json", """
                        {"model":{"type":"minecraft:range_dispatch","property":"minecraft:custom_model_data",
                        "entries":[{"threshold":1,"model":{"type":"minecraft:model","model":"test:item/a"}}]}}""")
                .flatItem("test", "a", (byte) 1);
        Path zip = pack.write(tmp.resolve("base.zip"));
        // Re-write with an extra STORED entry, then corrupt its bytes (its CRC no longer matches).
        Path out = tmp.resolve("merged.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(out));
             java.util.zip.ZipFile in = new java.util.zip.ZipFile(zip.toFile())) {
            for (var en = in.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                zos.putNextEntry(new ZipEntry(e.getName()));
                try (InputStream is = in.getInputStream(e)) {
                    is.transferTo(zos);
                }
                zos.closeEntry();
            }
            ZipEntry stored = new ZipEntry("assets/other/sounds/big.ogg");
            stored.setMethod(ZipEntry.STORED);
            stored.setSize(MARKER.length);
            CRC32 crc = new CRC32();
            crc.update(MARKER);
            stored.setCrc(crc.getValue());
            zos.putNextEntry(stored);
            zos.write(MARKER);
            zos.closeEntry();
        }
        byte[] bytes = Files.readAllBytes(out);
        int at = indexOf(bytes, MARKER);
        assertTrue(at >= 0);
        bytes[at] = 'X';
        Files.write(out, bytes);
        return out;
    }

    private static int indexOf(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= hay.length; i++) {
            for (int j = 0; j < needle.length; j++) if (hay[i + j] != needle[j]) continue outer;
            return i;
        }
        return -1;
    }

    @Test
    void conversionReadsOnlyTheEntriesItNeeds() throws IOException {
        Path merged = packWithCorruptUnrelatedEntry();
        // Reading the whole zip (what the converter used to do) fails on the corrupt entry...
        assertThrows(java.util.zip.ZipException.class, () -> {
            try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(merged))) {
                while (zis.getNextEntry() != null) zis.readAllBytes();
            }
        });
        // ...the converter never reads it.
        BedrockConversionResult result = new BedrockConverter(new BedrockConverterOptions("T", false))
                .convert(merged, tmp.resolve("out"));
        assertEquals(1, result.itemsConverted());
    }

    @Test
    void mapViewReadsEntriesOnDemand() throws IOException {
        Path zip = new TestPacks().json("a/b.json", "{}").bytes("c.png", new byte[] {9}).write(tmp.resolve("z.zip"));
        try (ZipEntryMap map = new ZipEntryMap(zip)) {
            assertEquals(List.of("a/b.json", "c.png"), List.copyOf(map.keySet()));
            assertEquals(2, map.size());
            assertTrue(map.containsKey("c.png"));
            assertFalse(map.containsKey("missing"));
            assertNull(map.get("missing"));
            assertArrayEquals(new byte[] {9}, map.get("c.png"));
            assertEquals("{}", new String(map.get("a/b.json"), StandardCharsets.UTF_8));
        }
    }
}
