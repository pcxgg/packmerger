package sh.pcx.packmerger.merge;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * The manifests ({@link PackManifest}) of the last published packs, newest first, kept in
 * {@code <dir>/<sha1>.json} with the order in {@code <dir>/history.txt}. {@code /pm diff}
 * compares the current pack with the newest one of different content.
 *
 * <p>Bukkit-free. Not thread-safe: callers serialise {@link #record} (the publish lock).</p>
 */
public final class PublishedManifests {

    /** How many published packs are remembered. */
    public static final int KEEP = 10;

    private final File dir;

    public PublishedManifests(File dir) {
        this.dir = dir;
    }

    /** Records a published pack as the newest; republishing known content just moves it to the front. */
    public void record(PackManifest manifest) throws IOException {
        Files.createDirectories(dir.toPath());
        Files.writeString(fileFor(manifest.sha1Hex()).toPath(), manifest.toJson(), StandardCharsets.UTF_8);
        List<String> order = history();
        order.remove(manifest.sha1Hex());
        order.add(0, manifest.sha1Hex());
        while (order.size() > KEEP) {
            String dropped = order.remove(order.size() - 1);
            Files.deleteIfExists(fileFor(dropped).toPath());
        }
        File tmp = new File(dir, "history.txt.tmp");
        Files.writeString(tmp.toPath(), String.join("\n", order) + "\n", StandardCharsets.UTF_8);
        Files.move(tmp.toPath(), new File(dir, "history.txt").toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    /** @return the newest published pack whose SHA-1 is not {@code sha1Hex}, or {@code null} */
    public PackManifest latestOtherThan(String sha1Hex) {
        for (String sha1 : history()) {
            if (sha1.equalsIgnoreCase(sha1Hex)) continue;
            PackManifest m = read(sha1);
            if (m != null) return m;
        }
        return null;
    }

    /** @return the SHA-1s of the remembered packs, newest first */
    public List<String> history() {
        File f = new File(dir, "history.txt");
        List<String> out = new ArrayList<>();
        if (!f.isFile()) return out;
        try {
            for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                String s = line.trim();
                if (s.matches("[0-9a-fA-F]{40}") && !out.contains(s)) out.add(s);
            }
        } catch (IOException e) {
            return out;
        }
        return out;
    }

    private PackManifest read(String sha1) {
        File f = fileFor(sha1);
        if (!f.isFile()) return null;
        try {
            return PackManifest.fromJson(Files.readString(f.toPath(), StandardCharsets.UTF_8));
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }

    private File fileFor(String sha1) {
        return new File(dir, sha1.toLowerCase() + ".json");
    }
}
