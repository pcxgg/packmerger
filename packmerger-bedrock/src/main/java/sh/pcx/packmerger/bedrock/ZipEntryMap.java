package sh.pcx.packmerger.bedrock;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * A read-only view of a zip's files as {@code path -> bytes}, read on demand.
 *
 * <p>The converter looks at a small part of the merged pack (item definitions, the
 * models they use and those models' textures), so only the entries it asks for are
 * inflated, one at a time; the rest of the pack is never held in memory. Iterating
 * the keys reads no entry data. A read failure is thrown as an
 * {@link UncheckedIOException}.</p>
 */
final class ZipEntryMap extends AbstractMap<String, byte[]> implements Closeable {

    private final ZipFile zip;
    private final List<String> names = new ArrayList<>();

    ZipEntryMap(Path file) throws IOException {
        this.zip = new ZipFile(file.toFile());
        for (var en = zip.entries(); en.hasMoreElements(); ) {
            ZipEntry e = en.nextElement();
            if (!e.isDirectory()) names.add(e.getName());
        }
    }

    @Override
    public byte[] get(Object key) {
        if (!(key instanceof String name)) return null;
        ZipEntry e = zip.getEntry(name);
        if (e == null || e.isDirectory()) return null;
        try (InputStream in = zip.getInputStream(e)) {
            return in.readAllBytes();
        } catch (IOException ex) {
            throw new UncheckedIOException("could not read " + name + " from the merged pack", ex);
        }
    }

    @Override
    public boolean containsKey(Object key) {
        if (!(key instanceof String name)) return false;
        ZipEntry e = zip.getEntry(name);
        return e != null && !e.isDirectory();
    }

    @Override
    public Set<Entry<String, byte[]>> entrySet() {
        return new AbstractSet<>() {
            @Override
            public Iterator<Entry<String, byte[]>> iterator() {
                Iterator<String> it = names.iterator();
                return new Iterator<>() {
                    @Override
                    public boolean hasNext() {
                        return it.hasNext();
                    }

                    @Override
                    public Entry<String, byte[]> next() {
                        String name = it.next();
                        return new Entry<>() {
                            @Override public String getKey() { return name; }
                            @Override public byte[] getValue() { return get(name); }
                            @Override public byte[] setValue(byte[] v) { throw new UnsupportedOperationException(); }
                        };
                    }
                };
            }

            @Override
            public int size() {
                return names.size();
            }
        };
    }

    @Override
    public void close() throws IOException {
        zip.close();
    }
}
