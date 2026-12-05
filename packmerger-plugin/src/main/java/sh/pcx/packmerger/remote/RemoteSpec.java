package sh.pcx.packmerger.remote;

/**
 * Declarative configuration for one remote pack source.
 *
 * <p>The {@link #alias} is what operators reference in {@code priority:} and
 * {@code server-packs:} lists — the plugin downloads the pack to
 * {@code packs/.remote-cache/<alias>.zip} and treats {@code <alias>} as the
 * pack name during discovery.</p>
 *
 * @param alias     short identifier referenced in priority lists
 * @param url       HTTP(S) URL to fetch the pack zip from
 * @param refresh   one of {@code "on-startup"}, {@code "on-reload"},
 *                  {@code "manual"}. Controls when {@link RemotePackManager}
 *                  will re-download this pack.
 * @param auth      optional authentication spec; may be {@code null} for public
 *                  resources
 * @param allowHttp if {@code false} (default) rejects non-HTTPS URLs; operators
 *                  opt in for internal artifact stores
 * @param sha256    optional pin: the lowercase hex SHA-256 the downloaded zip must
 *                  have ({@code null} = not pinned). A download with another hash is
 *                  discarded, and a cached copy with another hash is never merged.
 * @param schedule  optional scheduled re-fetch ({@code null} = only the refresh
 *                  policy and {@code /pm fetch}); see {@link RefreshSchedule}
 */
public record RemoteSpec(
        String alias,
        String url,
        String refresh,
        AuthSpec auth,
        boolean allowHttp,
        String sha256,
        RefreshSchedule schedule) {

    private static final java.util.regex.Pattern SHA256 = java.util.regex.Pattern.compile("[0-9a-f]{64}");

    public RemoteSpec {
        sha256 = normalizeSha256(sha256);
    }

    /** An unpinned, unscheduled spec. */
    public RemoteSpec(String alias, String url, String refresh, AuthSpec auth, boolean allowHttp) {
        this(alias, url, refresh, auth, allowHttp, null, null);
    }

    /** An unscheduled spec. */
    public RemoteSpec(String alias, String url, String refresh, AuthSpec auth, boolean allowHttp, String sha256) {
        this(alias, url, refresh, auth, allowHttp, sha256, null);
    }

    /**
     * Normalises a configured SHA-256 pin: trims, lower-cases and drops an optional
     * {@code sha256:} prefix. Blank means no pin.
     *
     * @throws IllegalArgumentException if it is not 64 hex digits
     */
    public static String normalizeSha256(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String s = raw.trim().toLowerCase(java.util.Locale.ROOT);
        if (s.startsWith("sha256:")) s = s.substring("sha256:".length()).trim();
        if (!SHA256.matcher(s).matches()) {
            throw new IllegalArgumentException("sha256 must be 64 hex digits, got '" + raw.trim() + "'");
        }
        return s;
    }

    /** @return {@code true} if the downloaded zip must match {@link #sha256()} */
    public boolean isPinned() { return sha256 != null; }

    /**
     * Authentication material for a remote fetch.
     *
     * @param type     {@code "none"}, {@code "bearer"}, or {@code "basic"}
     * @param token    bearer token (used when {@code type == "bearer"})
     * @param username basic-auth username
     * @param password basic-auth password
     */
    public record AuthSpec(String type, String token, String username, String password) {

        public static final AuthSpec NONE = new AuthSpec("none", null, null, null);

        public boolean isNone() {
            return type == null || type.equalsIgnoreCase("none");
        }
    }

    public boolean shouldFetchOnStartup() { return "on-startup".equalsIgnoreCase(refresh); }
    public boolean shouldFetchOnReload()  { return "on-reload".equalsIgnoreCase(refresh); }
}
