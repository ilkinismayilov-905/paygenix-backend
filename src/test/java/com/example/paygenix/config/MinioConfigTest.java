package com.example.paygenix.config;

import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MinioClient;
import io.minio.http.Method;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

// T-147: links for browsers are signed for the public storage address, while the API keeps its own route to it.
class MinioConfigTest {

    @Test
    void linksAreSignedForThePublicAddress() throws Exception {
        MinioConfig config = config("http://storage:8333", "https://203.0.113.10:8443");
        MinioClient api = config.minioClient();
        MinioClient presigner = config.minioPresigner(api);

        assertThat(presigner).isNotSameAs(api);
        String url = presigner.getPresignedObjectUrl(GetPresignedObjectUrlArgs.builder()
                .method(Method.GET).bucket("kyc").object("kyc/1/doc.png").expiry(60).build());
        assertThat(url).startsWith("https://203.0.113.10:8443/kyc/kyc/1/doc.png?").contains("X-Amz-Signature=");
    }

    @Test
    void withoutAPublicAddressOneClientDoesBoth() {
        MinioConfig blank = config("http://localhost:9000", "");
        MinioClient api = blank.minioClient();
        assertThat(blank.minioPresigner(api)).isSameAs(api);

        MinioConfig same = config("https://media.example.com", "https://media.example.com");
        MinioClient sameApi = same.minioClient();
        assertThat(same.minioPresigner(sameApi)).isSameAs(sameApi);
    }

    private static MinioConfig config(String url, String publicUrl) {
        MinioConfig config = new MinioConfig();
        ReflectionTestUtils.setField(config, "url", url);
        ReflectionTestUtils.setField(config, "publicUrl", publicUrl);
        ReflectionTestUtils.setField(config, "accessKey", "access");
        ReflectionTestUtils.setField(config, "secretKey", "secret-key");
        ReflectionTestUtils.setField(config, "region", "us-east-1");
        return config;
    }
}
