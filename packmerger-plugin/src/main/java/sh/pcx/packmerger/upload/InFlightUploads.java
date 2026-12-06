package sh.pcx.packmerger.upload;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The URLs uploaded by a publish that has not gone live yet: the main pack and every
 * per-client-version variant. S3 retention runs after each single upload, so while a
 * publish uploads its variants, the pack it uploaded first is neither published nor the
 * object just uploaded. Every URL tracked here is protected from retention until
 * {@link #clear()} is called, after the new record is live (or the publish failed).
 */
public final class InFlightUploads {

    private final Set<String> urls = ConcurrentHashMap.newKeySet();

    /**
     * Protects {@code url} until {@link #clear()}.
     *
     * @return {@code url}, for chaining at the upload site
     */
    public String track(String url) {
        if (url != null) urls.add(url);
        return url;
    }

    /** Ends the publish in progress: its URLs are now published, or the publish was abandoned. */
    public void clear() {
        urls.clear();
    }

    /**
     * @param published the URLs players are offered now (may be empty)
     * @return those URLs plus the ones of the publish in progress: what retention must keep
     */
    public List<String> protectedUrls(Collection<String> published) {
        List<String> all = new ArrayList<>(urls);
        if (published != null) all.addAll(published);
        return all;
    }
}
