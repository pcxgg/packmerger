package sh.pcx.packmerger.merge;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * {@code /pm diff}: what changed between two packs (files added, removed and changed,
 * by CRC-32 and size), and how much bigger or smaller they got.
 *
 * @param base    the older pack
 * @param target  the newer pack
 * @param added   files only in {@code target}
 * @param removed files only in {@code base}
 * @param changed files in both with different content
 */
public record PackDiff(PackManifest base, PackManifest target, List<Change> added, List<Change> removed,
                       List<Change> changed) {

    /** One file's change; a size is -1 on the side the file is missing from. */
    public record Change(String path, long oldSize, long newSize) {
        public long delta() {
            return Math.max(0, newSize) - Math.max(0, oldSize);
        }
    }

    public static PackDiff of(PackManifest base, PackManifest target) {
        List<Change> added = new ArrayList<>();
        List<Change> removed = new ArrayList<>();
        List<Change> changed = new ArrayList<>();
        for (Map.Entry<String, PackManifest.Entry> e : target.files().entrySet()) {
            PackManifest.Entry old = base.files().get(e.getKey());
            if (old == null) {
                added.add(new Change(e.getKey(), -1, e.getValue().size()));
            } else if (!old.equals(e.getValue())) {
                changed.add(new Change(e.getKey(), old.size(), e.getValue().size()));
            }
        }
        for (Map.Entry<String, PackManifest.Entry> e : base.files().entrySet()) {
            if (!target.files().containsKey(e.getKey())) {
                removed.add(new Change(e.getKey(), e.getValue().size(), -1));
            }
        }
        return new PackDiff(base, target, List.copyOf(added), List.copyOf(removed), List.copyOf(changed));
    }

    /** @return {@code true} if no file differs */
    public boolean identical() {
        return added.isEmpty() && removed.isEmpty() && changed.isEmpty();
    }

    /** @return the zip size difference (new minus old), in bytes */
    public long zipDelta() {
        return target.zipSize() - base.zipSize();
    }

    /** @return the uncompressed content size difference, in bytes */
    public long contentDelta() {
        return target.contentSize() - base.contentSize();
    }

    /** @return one summary line */
    public String summary() {
        return added.size() + " added, " + removed.size() + " removed, " + changed.size() + " changed; zip "
                + PackSizes.format(base.zipSize()) + " -> " + PackSizes.format(target.zipSize()) + " ("
                + PackSizes.signed(zipDelta()) + "), content " + PackSizes.signed(contentDelta());
    }

    /** @return one line per file: {@code + path (size)}, {@code - path (size)}, {@code ~ path (old -> new, delta)} */
    public List<String> lines() {
        List<String> out = new ArrayList<>();
        for (Change c : added) out.add("+ " + c.path() + " (" + PackSizes.format(c.newSize()) + ")");
        for (Change c : removed) out.add("- " + c.path() + " (" + PackSizes.format(c.oldSize()) + ")");
        for (Change c : changed) {
            out.add("~ " + c.path() + " (" + PackSizes.format(c.oldSize()) + " -> " + PackSizes.format(c.newSize())
                    + ", " + PackSizes.signed(c.delta()) + ")");
        }
        return out;
    }
}
