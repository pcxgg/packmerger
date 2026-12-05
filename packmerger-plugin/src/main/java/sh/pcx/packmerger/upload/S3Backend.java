package sh.pcx.packmerger.upload;

import java.io.File;

/**
 * The few object-store operations {@link S3UploadProvider} needs, free of SDK types.
 *
 * <p>The MinIO SDK and its dependencies are downloaded on demand, so nothing outside
 * {@link MinioS3Backend} may refer to an SDK class: this interface is the seam that
 * keeps the provider (and its unit tests) loadable without the SDK.</p>
 */
public interface S3Backend {

    /** User-metadata key recording which PackMerger instance uploaded an object. */
    String INSTANCE_METADATA = "packmerger-instance";

    /**
     * Uploads {@code file} as {@code key}.
     *
     * @param cacheControl the {@code Cache-Control} header stored with the object
     * @param acl          the canned ACL to request, or {@code null} for none (private buckets)
     * @param instanceId   stored as the object's {@link #INSTANCE_METADATA}
     */
    void upload(File file, String key, String cacheControl, String acl, String instanceId) throws Exception;

    /** @return a presigned GET URL for {@code key}, valid for {@code hours} hours */
    String presignGet(String key, int hours) throws Exception;

    /**
     * @return the {@link #INSTANCE_METADATA} of {@code key}; an empty string when the
     *         object has none, {@code null} when the object does not exist
     */
    String uploaderOf(String key) throws Exception;

    /** Deletes {@code key}. */
    void remove(String key) throws Exception;
}
