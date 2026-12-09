package com.payflow.tenancy;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import com.payflow.security.AuthHeaders;
import com.payflow.tenancy.mail.MailProperties;
import com.payflow.tenancy.mail.MailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;

/**
 * Self-service password reset (FR-1.6), two secrets, both mailed:
 *   1. POST /v1/auth/forgot-password {email} → mail with a 6-digit OTP
 *      (10 min) and a reset link /reset-password?token=… (30 min).
 *   2. POST /v1/auth/verify-reset-otp {otp, email|reset_token} → checks the
 *      OTP and hands back the usable reset token (the email path rotates the
 *      stored token so a fresh 256-bit value is issued).
 *   3. POST /v1/auth/reset-password {reset_token, new_password} → consumes
 *      the request atomically, rewrites the BCrypt hash and revokes every
 *      refresh token (all sessions die).
 *
 * Tight-security properties:
 * - Link token: 256-bit SecureRandom, stored only as SHA-256; single-use.
 * - OTP: 6 SecureRandom digits, stored only as BCrypt(cost 12); 10-min TTL;
 *   max 5 wrong attempts lock the request (a new mail is then required).
 * - No user enumeration: unknown emails burn a BCrypt verify and answer the
 *   same 202; throttled accounts skip the mail but also answer 202.
 * - A successful reset revokes ALL refresh tokens of the user.
 * - Confirmation mail is sent after the password actually changed.
 */
@Service
public class PasswordResetService {

    static final Duration LINK_TTL = Duration.ofMinutes(30);
    static final Duration OTP_TTL = Duration.ofMinutes(10);
    static final int OTP_LENGTH = 6;
    static final int MAX_OTP_ATTEMPTS = 5;
    static final int MAX_REQUESTS_PER_HOUR = 3;
    static final int MIN_PASSWORD_LENGTH = 12;

    /** Fixed BCrypt target burned when the email is unknown, to equalize timing. */
    private static final String DUMMY_BCRYPT_HASH =
            "$2a$12$C6UzMDM.H6dfI/f/IKcEeO7ZBkU3FgQ1mE5mXkQ6kMxG0d8wJFPUK";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository users;
    private final PasswordResetRequestRepository requests;
    private final RefreshTokenRepository refreshTokens;
    private final MailSender mail;
    private final MailProperties mailProperties;
    private final PasswordEncoder encoder;
    private final TransactionTemplate tx;

    public PasswordResetService(UserRepository users,
                                PasswordResetRequestRepository requests,
                                RefreshTokenRepository refreshTokens,
                                MailSender mail,
                                MailProperties mailProperties,
                                PasswordEncoder encoder,
                                PlatformTransactionManager transactionManager) {
        this.users = users;
        this.requests = requests;
        this.refreshTokens = refreshTokens;
        this.mail = mail;
        this.mailProperties = mailProperties;
        this.encoder = encoder;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** Step 1: create (or re-create) the reset request and mail the secrets. */
    public void requestReset(String email) {
        Optional<UserAccount> found =
                users.findByEmailIgnoreCase(normalize(email));
        if (found.isEmpty()) {
            encoder.matches("", DUMMY_BCRYPT_HASH); // timing equalizer, no user enumeration
            return;
        }
        UserAccount user = found.get();
        long recent = requests.countByUserIdAndCreatedAtAfter(
                user.getId(), Instant.now().minus(Duration.ofHours(1)));
        if (recent >= MAX_REQUESTS_PER_HOUR) {
            return; // silently skip: same 202 outside, no mail storm
        }
        String otp = generateOtp();
        String token = newLinkToken();
        inNewTx(() -> {
            requests.supersedeActive(user.getId(), Instant.now());
            requests.save(new PasswordResetRequest(user.getId(),
                    AuthHeaders.sha256Hex(token), encoder.encode(otp),
                    Instant.now().plus(LINK_TTL), Instant.now().plus(OTP_TTL)));
        });
        mail.send(user.getEmail(), "PayFlow password reset", resetMailBody(otp, token));
    }

    /** Step 2a: verify the OTP for the email path; issues a fresh reset token. */
    public OtpVerified verifyOtpByEmail(String email, String otp) {
        UserAccount user = users.findByEmailIgnoreCase(normalize(email))
                .orElseThrow(this::invalidResetCode);
        PasswordResetRequest row = requests
                .findFirstByUserIdAndUsedFalseOrderByCreatedAtDesc(user.getId())
                .orElseThrow(this::invalidResetCode);
        verifyOtp(row, otp);
        // Rotate: the email path never held the link token, mint one now.
        String fresh = newLinkToken();
        inNewTx(() -> requests.rotateTokenHash(row.getId(), AuthHeaders.sha256Hex(fresh)));
        return new OtpVerified(fresh, remainingSeconds(row));
    }

    /** Step 2b: verify the OTP for the link path (token came from the mail link). */
    public OtpVerified verifyOtpByToken(String token, String otp) {
        PasswordResetRequest row = activeByToken(token);
        verifyOtp(row, otp);
        return new OtpVerified(token, remainingSeconds(row));
    }

    /** Step 3: consume the request and change the password; kills all sessions. */
    public void reset(String token, String newPassword) {
        if (newPassword == null || newPassword.length() < MIN_PASSWORD_LENGTH) {
            throw new ApiProblemException(ErrorCode.VALIDATION_FAILED,
                    "Password must be at least 12 characters");
        }
        PasswordResetRequest row = activeByToken(token);
        if (!row.isOtpVerified()) {
            throw invalidResetToken(); // the OTP gate was never passed
        }
        if (row.getExpiresAt().isBefore(Instant.now())) {
            throw invalidResetToken();
        }
        int claimed = inNewTx(() -> requests.claimForReset(row.getId(), Instant.now()));
        if (claimed == 0) {
            throw invalidResetToken(); // replayed link
        }
        UserAccount user = users.findById(row.getUserId())
                .orElseThrow(this::invalidResetToken);
        user.setPasswordHash(encoder.encode(newPassword));
        inNewTx(() -> {
            users.save(user);
            // Kill every session: all refresh tokens of this user are revoked.
            refreshTokens.revokeAllForUser(user.getId());
        });
        mail.send(user.getEmail(), "PayFlow password changed",
                "Your PayFlow password was changed successfully at "
                        + Instant.now() + ".\n\n"
                        + "If this was not you, contact support immediately — "
                        + "all active sessions were signed out.\n");
    }

    private PasswordResetRequest activeByToken(String token) {
        return requests.findByTokenHash(AuthHeaders.sha256Hex(token == null ? "" : token))
                .orElseThrow(this::invalidResetToken);
    }

    private void verifyOtp(PasswordResetRequest row, String otp) {
        if (row.isUsed()) {
            throw invalidResetCode();
        }
        if (row.getOtpExpiresAt().isBefore(Instant.now())) {
            throw invalidResetCode();
        }
        if (row.getOtpAttempts() >= MAX_OTP_ATTEMPTS) {
            throw new ApiProblemException(ErrorCode.RATE_LIMITED,
                    "Too many incorrect reset codes; request a new reset email");
        }
        if (!encoder.matches(otp == null ? "" : otp, row.getOtpHash())) {
            recordFailedAttempt(row.getId());
        }
        inNewTx(() -> requests.markOtpVerified(row.getId()));
    }

    /** Own committed transaction, so the failure that follows cannot roll it back. */
    private void recordFailedAttempt(java.util.UUID id) {
        inNewTx(() -> requests.bumpOtpAttempts(id));
        int attempts = requests.findById(id)
                .map(PasswordResetRequest::getOtpAttempts)
                .orElse(MAX_OTP_ATTEMPTS);
        if (attempts >= MAX_OTP_ATTEMPTS) {
            inNewTx(() -> requests.lock(id, Instant.now()));
            throw new ApiProblemException(ErrorCode.RATE_LIMITED,
                    "Too many incorrect reset codes; request a new reset email");
        }
        throw invalidResetCode();
    }

    private int remainingSeconds(PasswordResetRequest row) {
        long seconds = Duration.between(Instant.now(), row.getExpiresAt()).toSeconds();
        return (int) Math.max(0, seconds);
    }

    private ApiProblemException invalidResetCode() {
        return new ApiProblemException(ErrorCode.UNAUTHENTICATED,
                "Invalid or expired reset code");
    }

    private ApiProblemException invalidResetToken() {
        return new ApiProblemException(ErrorCode.UNAUTHENTICATED,
                "Invalid or expired reset token");
    }

    private static String normalize(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    private static String generateOtp() {
        StringBuilder sb = new StringBuilder(OTP_LENGTH);
        for (int i = 0; i < OTP_LENGTH; i++) {
            sb.append(RANDOM.nextInt(10));
        }
        return sb.toString();
    }

    private static String newLinkToken() {
        byte[] bytes = new byte[32]; // 256 bits
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String resetMailBody(String otp, String token) {
        String base = mailProperties.frontendBaseUrl();
        return "You (or someone else) requested a password reset for your PayFlow account.\n\n"
                + "One-time code (OTP): " + otp + "\n"
                + "  - valid for 10 minutes\n\n"
                + "Reset link:\n" + base + "/reset-password?token=" + token + "\n"
                + "  - valid for 30 minutes\n\n"
                + "Setting a new password needs BOTH the link (or its token) and the "
                + "6-digit code from this email.\n\n"
                + "If you did not request a reset, ignore this email — your password "
                + "stays unchanged.\n";
    }

    private <T> T inNewTx(java.util.function.Supplier<T> work) {
        TransactionTemplate requiresNew = new TransactionTemplate(tx.getTransactionManager());
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return requiresNew.execute(status -> work.get());
    }

    private void inNewTx(Runnable work) {
        inNewTx(() -> {
            work.run();
            return null;
        });
    }

    public record OtpVerified(String resetToken, int expiresIn) {
    }
}
