package sh.pcx.packmerger.upload;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class PolymathMultipartTest {

    @TempDir Path dir;

    @Test
    void bodyStreamsThePackBetweenTheFormFields() throws Exception {
        byte[] pack = new byte[200_000];
        for (int i = 0; i < pack.length; i++) pack[i] = (byte) (i * 31);
        Path file = dir.resolve("merged.zip");
        Files.write(file, pack);

        AtomicReference<byte[]> received = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/upload", ex -> {
            received.set(ex.getRequestBody().readAllBytes());
            ex.sendResponseHeaders(204, -1);
            ex.close();
        });
        server.start();
        try {
            HttpRequest.BodyPublisher body = PolymathUploadProvider.multipartBody("sec", "srv", file);
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/upload"))
                    .POST(body).build();
            HttpClient.newHttpClient().send(req, HttpResponse.BodyHandlers.discarding());
        } finally {
            server.stop(0);
        }

        String b = PolymathUploadProvider.boundary();
        ByteArrayOutputStream expected = new ByteArrayOutputStream();
        expected.write(("--" + b + "\r\nContent-Disposition: form-data; name=\"secret\"\r\n\r\nsec\r\n"
                + "--" + b + "\r\nContent-Disposition: form-data; name=\"id\"\r\n\r\nsrv\r\n"
                + "--" + b + "\r\nContent-Disposition: form-data; name=\"pack\"; filename=\"merged-pack.zip\"\r\n"
                + "Content-Type: application/zip\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        expected.write(pack);
        expected.write(("\r\n--" + b + "--\r\n").getBytes(StandardCharsets.UTF_8));
        assertArrayEquals(expected.toByteArray(), received.get());
    }

    @Test
    void missingPackFileFailsBeforeSending() {
        assertThrows(java.io.FileNotFoundException.class,
                () -> PolymathUploadProvider.multipartBody("s", "i", dir.resolve("absent.zip")));
    }

    @Test
    void variantsGoUpUnderAnIdOfTheirOwn() {
        assertEquals("lobby-legacy", PolymathUploadProvider.variantId("lobby", "legacy"));
    }
}
