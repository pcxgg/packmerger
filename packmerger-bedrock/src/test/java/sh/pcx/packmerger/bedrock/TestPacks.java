package sh.pcx.packmerger.bedrock;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Builds merged-pack zips for converter tests and reads the results back. */
final class TestPacks {

    final Map<String, byte[]> files = new LinkedHashMap<>();

    TestPacks json(String path, String json) {
        files.put(path, json.getBytes(StandardCharsets.UTF_8));
        return this;
    }

    TestPacks bytes(String path, byte[] bytes) {
        files.put(path, bytes);
        return this;
    }

    /** A flat item model {@code ns:item/name} with layer0 {@code ns:item/name} and its texture. */
    TestPacks flatItem(String ns, String name, byte textureByte) {
        json("assets/" + ns + "/models/item/" + name + ".json",
                "{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"" + ns + ":item/" + name + "\"}}");
        return bytes("assets/" + ns + "/textures/item/" + name + ".png", new byte[]{textureByte});
    }

    Path write(Path zip) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (Map.Entry<String, byte[]> e : files.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
        return zip;
    }

    BedrockConversionResult convert(Path tmp, BedrockConverterOptions options) throws IOException {
        return new BedrockConverter(options).convert(write(tmp.resolve("merged.zip")), tmp.resolve("out"));
    }

    static JsonObject mappings(BedrockConversionResult result) throws IOException {
        return JsonParser.parseString(Files.readString(result.geyserMappingsFile())).getAsJsonObject();
    }

    static JsonArray definitions(BedrockConversionResult result, String javaItem) throws IOException {
        return mappings(result).getAsJsonObject("items").getAsJsonArray(javaItem);
    }

    static Map<String, byte[]> readZip(Path zip) throws IOException {
        Map<String, byte[]> out = new LinkedHashMap<>();
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            var e = zf.entries();
            while (e.hasMoreElements()) {
                ZipEntry entry = e.nextElement();
                if (entry.isDirectory()) continue;
                out.put(entry.getName(), zf.getInputStream(entry).readAllBytes());
            }
        }
        return out;
    }
}
