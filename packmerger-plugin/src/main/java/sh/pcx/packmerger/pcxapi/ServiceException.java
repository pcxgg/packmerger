package sh.pcx.packmerger.pcxapi;

/**
 * Why an admin's request to the PCX service ({@code language download}, {@code report}) did not
 * work. The message is plain English for that admin. Never thrown by the start-up checks, which
 * fail silently.
 */
public final class ServiceException extends Exception {

    /** What kind of failure, for the command's choice of message. */
    public enum Kind {
        /** No connection, a timeout, or the service had a problem of its own (5xx). */
        UNREACHABLE,
        /** The thing asked for does not exist. */
        NOT_FOUND,
        /** Too many reports; {@link #retryAfterSeconds()} says how long to wait. */
        RATE_LIMITED,
        /** The service refused the request (4xx). */
        REFUSED,
        /** The answer was not what the contract promises (a checksum, a size, a missing field). */
        BAD_ANSWER,
        /** The plugin was asked for something malformed before anything was sent. */
        INVALID
    }

    private final Kind kind;
    private final long retryAfterSeconds;

    public ServiceException(Kind kind, String message) {
        this(kind, message, 0);
    }

    public ServiceException(Kind kind, String message, long retryAfterSeconds) {
        super(message, null, false, false);
        this.kind = kind;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public Kind kind() {
        return kind;
    }

    /** Seconds to wait before trying again; 0 unless {@link Kind#RATE_LIMITED}. */
    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
