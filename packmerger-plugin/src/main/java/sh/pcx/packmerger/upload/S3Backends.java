package sh.pcx.packmerger.upload;

import sh.pcx.packmerger.config.ConfigManager;
import sh.pcx.packmerger.remote.RemotePackManager;

/**
 * Creates the SDK-backed {@link S3Backend}. Kept apart from every class that is loaded
 * at startup: calling {@link #minio} is what first touches the MinIO SDK, so it must
 * only happen after the runtime libraries were loaded.
 */
public final class S3Backends {

    private S3Backends() {}

    /** @return a backend for {@code cfg}, with {@code ${ENV}} credentials resolved */
    public static S3Backend minio(ConfigManager.S3Config cfg) {
        return new MinioS3Backend(cfg.endpoint(), cfg.region(), cfg.bucket(),
                RemotePackManager.substituteEnv(cfg.accessKey()),
                RemotePackManager.substituteEnv(cfg.secretKey()));
    }
}
