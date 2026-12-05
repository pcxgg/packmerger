package sh.pcx.packmerger.upload;

import io.minio.GetPresignedObjectUrlArgs;
import io.minio.Http;
import io.minio.MinioClient;
import io.minio.RemoveObjectArgs;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import io.minio.UploadObjectArgs;
import io.minio.errors.ErrorResponseException;

import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * {@link S3Backend} on the MinIO Java SDK, which speaks to AWS S3, Cloudflare R2 and
 * Backblaze B2 alike.
 *
 * <p>This is the only class that imports the SDK. It must not be loaded before the
 * runtime libraries are on the plugin's classpath; {@link S3UploadProvider} creates it
 * only after {@code PackMergerLoader.ensureRuntimeLibraries()} succeeded.</p>
 */
final class MinioS3Backend implements S3Backend {

    private final MinioClient client;
    private final String bucket;

    MinioS3Backend(String endpoint, String region, String bucket, String accessKey, String secretKey) {
        this.bucket = bucket;
        this.client = MinioClient.builder()
                .endpoint(endpoint)
                .region(region)
                .credentials(accessKey, secretKey)
                .build();
    }

    @Override
    public void upload(File file, String key, String cacheControl, String acl, String instanceId) throws Exception {
        Map<String, String> headers = new HashMap<>();
        headers.put("Cache-Control", cacheControl);
        // Most S3-compatible stores interpret x-amz-acl; R2 ignores it (rely on bucket policy)
        if (acl != null) headers.put("x-amz-acl", acl);

        Map<String, String> userMetadata = new HashMap<>();
        userMetadata.put(INSTANCE_METADATA, instanceId);

        client.uploadObject(UploadObjectArgs.builder()
                .bucket(bucket)
                .object(key)
                .filename(file.getAbsolutePath())
                .contentType("application/zip")
                .headers(headers)
                .userMetadata(userMetadata)
                .build());
    }

    @Override
    public String presignGet(String key, int hours) throws Exception {
        return client.getPresignedObjectUrl(GetPresignedObjectUrlArgs.builder()
                .method(Http.Method.GET)
                .bucket(bucket)
                .object(key)
                .expiry(hours, TimeUnit.HOURS)
                .build());
    }

    @Override
    public String uploaderOf(String key) throws Exception {
        try {
            StatObjectResponse stat = client.statObject(StatObjectArgs.builder().bucket(bucket).object(key).build());
            String owner = stat.headers().get("x-amz-meta-" + INSTANCE_METADATA);
            return owner == null ? "" : owner;
        } catch (ErrorResponseException e) {
            if (e.response() != null && e.response().code() == 404) return null;
            throw e;
        }
    }

    @Override
    public void remove(String key) throws Exception {
        client.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(key).build());
    }
}
