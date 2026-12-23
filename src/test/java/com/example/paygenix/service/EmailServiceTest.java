package com.example.paygenix.service;

import org.junit.jupiter.api.Test;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class EmailServiceTest {

    private static final class CapturingMailSender extends JavaMailSenderImpl {
        final List<SimpleMailMessage> sent = new ArrayList<>();

        @Override
        public void send(SimpleMailMessage simpleMessage) {
            sent.add(new SimpleMailMessage(simpleMessage));
        }
    }

    @Test
    void setsConfiguredFromAddressOnEveryMessageForSmtpProvidersLikeResend() {
        CapturingMailSender sender = new CapturingMailSender();
        EmailService service = new EmailService(sender, "  Paygenix <noreply@example.test>  ");

        service.sendOtp("user@example.test", "123456");
        service.sendAccountExists("user@example.test");
        service.sendEmailChanged("user@example.test");
        service.sendEmailChangeCode("user@example.test", "654321");
        service.sendKycDecision("user@example.test", true, null);
        service.sendPinChanged("user@example.test", "https://example.test/security/sign-out?token=abc");
        service.sendFirstPinSet("user@example.test", "https://example.test/security/sign-out?token=abc");
        service.sendAdminEmailAssigned("user@example.test");

        assertThat(sender.sent)
                .hasSize(8)
                .allSatisfy(msg -> {
                    assertThat(msg.getFrom()).isEqualTo("Paygenix <noreply@example.test>");
                    assertThat(msg.getTo()).containsExactly("user@example.test");
                    assertThat(msg.getSubject()).startsWith("Paygenix – ");
                    assertThat(msg.getText()).isNotBlank();
                });
    }

    @Test
    void leavesFromNullWhenMailFromIsBlank() {
        CapturingMailSender sender = new CapturingMailSender();
        EmailService service = new EmailService(sender, "   ");

        service.sendOtp("user@example.test", "123456");

        assertThat(sender.sent).singleElement()
                .satisfies(msg -> assertThat(msg.getFrom()).isNull());
    }
}
