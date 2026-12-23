package com.example.paygenix.media;

import com.example.paygenix.exceptions.ApiException;
import io.minio.GetPresignedObjectUrlArgs;
import com.example.paygenix.config.MinioConfig;
import io.minio.MinioClient;
import io.minio.RemoveObjectArgs;
import io.minio.http.Method;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

/**
 * Identity documents, in their own private bucket (T-070). The owner never gets a link back; reviewers get a
 * short-lived presigned URL per look.
 */
@Slf4j
@Service
public class KycDocumentStorage extends AbstractMediaStorage {

    static final Map<String, String> DOCUMENT_TYPES = Map.of("image/jpeg", ".jpg", "image/png", ".png", "image/webp", ".webp");
    static final int PRESIGN_SECONDS = 300;

    @Value("${minio.bucket.kyc:kyc}")
    private String bucket;

    private final MinioClient presigner;

    public KycDocumentStorage(MinioClient minioClient, @Qualifier(MinioConfig.PRESIGNER) MinioClient presigner) {
        super(minioClient);
        this.presigner = presigner;
    }

    public String upload(MultipartFile file, Long userId) {
        return uploadForUser(file, bucket, "kyc", userId, DOCUMENT_TYPES);
    }

    /** Type and content check only, so a wrong file is refused before anything counts or is stored. */
    public void check(MultipartFile file) {
        checkedExtension(file, DOCUMENT_TYPES);
    }

    // Best effort: a document no submission references (the insert failed); a failure only leaves it behind.
    public void deleteQuietly(String objectKey) {
        try {
            delete(objectKey);
        } catch (Exception e) {
            log.warn("Removing object {} from bucket {} failed; it stays in storage", objectKey, bucket, e);
        }
    }

    /** Deleting an object that is already gone succeeds, so a repeated run is harmless. */
    public void delete(String objectKey) throws Exception {
        minioClient.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(objectKey).build());
    }

    public String presign(String objectKey) {
        try {
            return presigner.getPresignedObjectUrl(GetPresignedObjectUrlArgs.builder()
                    .method(Method.GET).bucket(bucket).object(objectKey).expiry(PRESIGN_SECONDS).build());
        } catch (Exception e) {
            log.error("Presigning a KYC document in bucket {} failed", bucket, e);
            throw ApiException.mediaUnavailable();
        }
    }
}
