package com.example.paygenix.config;

import io.minio.MinioClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

@Configuration
public class MinioConfig {

    /** Name of the client that signs links for browsers (see {@link #minioPresigner}). */
    public static final String PRESIGNER = "minioPresigner";

    @Value("${minio.url}")
    private String url;

    // T-147: where browsers reach the storage, when that differs from where the API does (e.g. the API talks to
    // http://storage:8333 on the compose network and browsers get https://SERVER_IP:8443). Blank: the same as url.
    @Value("${minio.public-url:}")
    private String publicUrl;

    @Value("${minio.access-key}")
    private String accessKey;

    @Value("${minio.secret-key}")
    private String secretKey;

    // Known up front, so presigning is pure signing: without it the client asks the server for the bucket's region
    // first, and a storage outage turned every presign (the whole story feed) into a 503.
    @Value("${minio.region:us-east-1}")
    private String region;

    /** Uploads, deletes and checks: the API's own route to the storage. */
    @Bean
    @Primary
    public MinioClient minioClient() {
        return client(url);
    }

    /**
     * Presigned links: signed for the host the browser will call, since the host is part of the signature. Signing
     * makes no network call (the region is set), so this client never needs to reach that address itself.
     */
    @Bean(PRESIGNER)
    public MinioClient minioPresigner(MinioClient minioClient) {
        return publicUrl.isBlank() || publicUrl.equals(url) ? minioClient : client(publicUrl);
    }

    private MinioClient client(String endpoint) {
        return MinioClient.builder()
                .endpoint(endpoint)
                .credentials(accessKey, secretKey)
                .region(region)
                .build();
    }
}
