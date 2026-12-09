package com.payflow.tenancy;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * One password-reset request (FR-1.6). The email-link token and the OTP are
 * never stored in clear: token_hash is SHA-256, otp_hash is BCrypt. A request
 * is consumable only when the OTP was verified AND the token is presented,
 * and it is single-use (claimed atomically).
 */
@Entity
@Table(name = "password_reset_requests")
public class PasswordResetRequest {

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "token_hash", nullable = false, length = 64)
    private String tokenHash;

    @Column(name = "otp_hash", nullable = false)
    private String otpHash;

    @Column(name = "otp_attempts", nullable = false)
    private int otpAttempts;

    @Column(name = "otp_verified", nullable = false)
    private boolean otpVerified;

    @Column(nullable = false)
    private boolean used;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "otp_expires_at", nullable = false)
    private Instant otpExpiresAt;

    @Column(name = "used_at")
    private Instant usedAt;

    protected PasswordResetRequest() {
    }

    public PasswordResetRequest(UUID userId, String tokenHash, String otpHash,
                                Instant expiresAt, Instant otpExpiresAt) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.tokenHash = tokenHash;
        this.otpHash = otpHash;
        this.otpAttempts = 0;
        this.otpVerified = false;
        this.used = false;
        this.createdAt = Instant.now();
        this.expiresAt = expiresAt;
        this.otpExpiresAt = otpExpiresAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public String getTokenHash() {
        return tokenHash;
    }

    public String getOtpHash() {
        return otpHash;
    }

    public int getOtpAttempts() {
        return otpAttempts;
    }

    public boolean isOtpVerified() {
        return otpVerified;
    }

    public boolean isUsed() {
        return used;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getOtpExpiresAt() {
        return otpExpiresAt;
    }

    public Instant getUsedAt() {
        return usedAt;
    }

    // Package-private test seams: the lifecycle fields are driven by the
    // repository queries in production; unit tests simulate the outcomes.
    void setOtpAttemptsForTest(int attempts) {
        this.otpAttempts = attempts;
    }

    void setOtpVerifiedForTest(boolean verified) {
        this.otpVerified = verified;
    }

    void setUsedForTest(boolean used) {
        this.used = used;
    }

    void setExpiresAtForTest(Instant instant) {
        this.expiresAt = instant;
    }

    void setOtpExpiresAtForTest(Instant instant) {
        this.otpExpiresAt = instant;
    }
}
