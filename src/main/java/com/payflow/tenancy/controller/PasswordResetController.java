package com.payflow.tenancy.controller;

import com.payflow.tenancy.PasswordResetService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Self-service password reset (FR-1.6): forgot-password mails an OTP and a
 * reset link; verify-reset-otp checks the code and returns the reset token;
 * reset-password consumes both and rotates the password. All three are
 * permitAll + auth-bucket rate limited (SecurityConfig / RateLimitFilter).
 * Responses never reveal whether the email exists.
 */
@RestController
@RequestMapping("/v1/auth")
public class PasswordResetController {

    private final PasswordResetService resetService;

    public PasswordResetController(PasswordResetService resetService) {
        this.resetService = resetService;
    }

    public record ForgotPasswordRequest(@NotBlank @Email String email) {
    }

    public record VerifyResetOtpRequest(@NotBlank String otp, String email, String resetToken) {
    }

    public record ResetPasswordRequest(@NotBlank String resetToken, @NotBlank String newPassword) {
    }

    public record RequestAccepted(String status) {
    }

    public record OtpVerified(String resetToken, int expiresIn) {
    }

    @PostMapping("/forgot-password")
    public ResponseEntity<RequestAccepted> forgot(@Valid @RequestBody ForgotPasswordRequest req) {
        resetService.requestReset(req.email());
        // 202 regardless of account existence — no user enumeration.
        return ResponseEntity.accepted().body(new RequestAccepted("accepted"));
    }

    @PostMapping("/verify-reset-otp")
    public OtpVerified verifyOtp(@Valid @RequestBody VerifyResetOtpRequest req) {
        boolean hasEmail = req.email() != null && !req.email().isBlank();
        boolean hasToken = req.resetToken() != null && !req.resetToken().isBlank();
        if (hasEmail == hasToken) {
            throw new com.payflow.common.error.ApiProblemException(
                    com.payflow.common.error.ErrorCode.VALIDATION_FAILED,
                    "Provide exactly one of email or reset_token");
        }
        PasswordResetService.OtpVerified verified = hasEmail
                ? resetService.verifyOtpByEmail(req.email(), req.otp())
                : resetService.verifyOtpByToken(req.resetToken(), req.otp());
        return new OtpVerified(verified.resetToken(), verified.expiresIn());
    }

    @PostMapping("/reset-password")
    public ResponseEntity<Void> reset(@Valid @RequestBody ResetPasswordRequest req) {
        resetService.reset(req.resetToken(), req.newPassword());
        return ResponseEntity.noContent().build();
    }
}
