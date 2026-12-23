package com.example.paygenix.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

@Service
public class EmailService {

    private final JavaMailSender mailSender;
    private final String from;

    public EmailService(JavaMailSender mailSender, @Value("${app.mail.from:}") String from) {
        this.mailSender = mailSender;
        this.from = from == null || from.isBlank() ? null : from.trim();
    }

    public void sendOtp(String to, String otp) {
        send(to, "Paygenix – OTP Verification", "Your verification code is: " + otp);
    }

    // Sent instead of a code when someone starts sign-up with a registered email, so both cases cost one mail.
    public void sendAccountExists(String to) {
        send(to, "Paygenix – you already have an account",
                "Someone tried to sign up with this email. If it was you, sign in instead; "
                        + "if you forgot your password, reset it. If it was not you, you can ignore this message.");
    }

    // Sent to the previous address after an email change, so a takeover does not go unnoticed.
    public void sendEmailChanged(String to) {
        send(to, "Paygenix – your sign-in email was changed",
                "The sign-in email of your Paygenix account was changed and all devices were signed out. "
                        + "If you did not do this, contact Paygenix support right away.");
    }

    // Second code of an email change, sent to the address the account has now (T-106).
    public void sendEmailChangeCode(String to, String otp) {
        send(to, "Paygenix – confirm changing your sign-in email",
                "Someone asked to change the sign-in email of your Paygenix account. Your code is: " + otp
                        + "\nIf this was not you, do not share this code with anyone and change your PIN.");
    }

    // Result of an identity review (T-070). The reason is the reviewer's text for the user.
    public void sendKycDecision(String to, boolean approved, String reason) {
        send(to,
                approved ? "Paygenix – your identity is verified" : "Paygenix – we could not verify your identity",
                approved
                        ? "We checked your document and your Paygenix account is now verified."
                        : "We could not verify your identity with the document you sent: " + reason
                                + "\nOpen Paygenix and send a new photo of your document.");
    }

    // Sent after any PIN change (T-139) with a one-time link that signs out every device without signing in.
    public void sendPinChanged(String to, String signOutAllUrl) {
        send(to, "Paygenix – your PIN was changed",
                "The transaction PIN of your Paygenix account was changed.\n"
                        + "If this was not you, sign out every device right away:\n"
                        + signOutAllUrl);
    }

    // Sent when an account without a PIN gets its first one (T-161), with the same one-time link.
    public void sendFirstPinSet(String to, String signOutAllUrl) {
        send(to, "Paygenix – a PIN was set on your account",
                "Your Paygenix account now has a transaction PIN. It confirms transfers and payments.\n"
                        + "If this was not you, sign out every device right away:\n"
                        + signOutAllUrl + "\n"
                        + "Then secure your Google account, sign in again and choose \"Forgot PIN?\" to replace the PIN.");
    }

    // Sent to the new address after an admin updates a verified user's sign-in email (T-108).
    public void sendAdminEmailAssigned(String to) {
        send(to, "Paygenix – your new sign-in email is active",
                "Paygenix support updated the sign-in email of your verified account to this address and signed out all devices.\n"
                        + "You can now sign in with this email address. If you did not request this, contact Paygenix support right away.");
    }

    public void sendPasswordResetCode(String to, String otp) {
        send(to, "Paygenix – reset your password",
                "Your password reset code is: " + otp + "\nIt works for 10 minutes. "
                        + "If you did not ask for it, ignore this message and do not share the code with anyone.");
    }

    // Sent instead of a code: Google accounts have no Paygenix password.
    public void sendPasswordResetUseGoogle(String to) {
        send(to, "Paygenix – sign in with Google",
                "Someone asked to reset the password of your Paygenix account. The account has no password: "
                        + "you sign in with Google. If it was not you, you can ignore this message.");
    }

    public void sendPasswordChanged(String to) {
        send(to, "Paygenix – your password was changed",
                "The password of your Paygenix account was changed and other devices were signed out.\n"
                        + "If this was not you, secure your email account first, then choose \"Forgot password?\" on the sign-in screen.");
    }

    private void send(String to, String subject, String text) {
        SimpleMailMessage message = new SimpleMailMessage();
        if (from != null) {
            message.setFrom(from);
        }
        message.setTo(to);
        message.setSubject(subject);
        message.setText(text);
        mailSender.send(message);
    }
}
