package com.example.paygenix.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

// T-163: a short secret must stop the start, not the first sign-in
class JwtConfigTest {

    private final ApplicationContextRunner app = new ApplicationContextRunner().withUserConfiguration(JwtConfig.class);

    @Test
    void aSecretUnder32BytesStopsTheStartWithoutPrintingIt() {
        String secret = "short-secret-of-31-bytes-000000";
        app.withPropertyValues("JWT_SECRET=" + secret).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining("JWT_SECRET must be at least 32 bytes");
            assertThat(context.getStartupFailure().toString()).doesNotContain(secret);
        });
    }

    @Test
    void aSecretOf32BytesStarts() {
        app.withPropertyValues("JWT_SECRET=" + "x".repeat(32)).run(context -> assertThat(context).hasNotFailed());
    }
}
