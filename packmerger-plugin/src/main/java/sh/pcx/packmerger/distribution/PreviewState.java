package sh.pcx.packmerger.distribution;

import sh.pcx.packmerger.merge.MergeProvenance;

import java.io.File;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The pending {@code /pm preview}: a candidate pack built and sent to one player without
 * touching the published record, until {@code confirm} publishes it or {@code cancel}
 * drops it. At most one preview is pending; a new one replaces it. Bukkit-free.
 */
public final class PreviewState {

    /**
     * One preview.
     *
     * @param target           the player shown the candidate
     * @param targetName       their name (for messages after they left)
     * @param candidate        the candidate zip
     * @param sha1Hex          its SHA-1
     * @param url              where the player downloads it from
     * @param liveSha1AtStart  the published pack's SHA-1 when the candidate was built ({@code null} if none)
     * @param validationFailed the candidate failed validation (errors, or warnings with fail-on-warnings)
     * @param errors           validation errors
     * @param warnings         validation warnings
     * @param provenance       the candidate's merge provenance
     * @param at               when it was built
     */
    public record Session(UUID target, String targetName, File candidate, String sha1Hex, String url,
                          String liveSha1AtStart, boolean validationFailed, int errors, int warnings,
                          MergeProvenance provenance, Instant at) {}

    private final AtomicReference<Session> current = new AtomicReference<>();

    /** Makes {@code session} the pending preview. @return the one it replaced, or {@code null} */
    public Session start(Session session) {
        return current.getAndSet(Objects.requireNonNull(session));
    }

    /** @return the pending preview, or {@code null} */
    public Session current() {
        return current.get();
    }

    /** Ends the pending preview. @return it, or {@code null} if there was none */
    public Session take() {
        return current.getAndSet(null);
    }

    /** Ends {@code session} if it is still the pending one. @return {@code true} if it was */
    public boolean takeIfCurrent(Session session) {
        return current.compareAndSet(session, null);
    }

    /**
     * Why {@code confirm} must not publish the candidate now, or {@code null} if it may.
     *
     * @param liveSha1Now          the published pack's SHA-1 now ({@code null} if none)
     * @param rollbackOnErrors     {@code validation.rollback-on-errors}
     * @param previousOutputExists a merged pack exists that would stay live instead
     */
    public static String confirmBlocker(Session session, String liveSha1Now, boolean rollbackOnErrors,
                                        boolean previousOutputExists) {
        if (!Objects.equals(session.liveSha1AtStart(), liveSha1Now)) {
            return "another pack was published after this preview was built; run /pm preview again";
        }
        if (session.validationFailed() && rollbackOnErrors && previousOutputExists) {
            return "the candidate failed validation (" + session.errors() + " error(s), " + session.warnings()
                    + " warning(s)) and validation.rollback-on-errors keeps the current pack";
        }
        return null;
    }
}
