package com.payflow.tenancy;

import com.payflow.common.error.ApiProblemException;
import com.payflow.security.AuthHeaders;
import com.payflow.tenancy.mail.MailProperties;
import com.payflow.tenancy.mail.MailSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * PasswordResetService unit tests (FR-1.6): OTP + link token security
 * semantics — lockout, expiry, single use, no user enumeration, session
 * revocation on success.
 */
class PasswordResetServiceTest {

    private static final String EMAIL = "admin@payflow.test";
    /** The raw link token a test uses; lookups must be keyed by its SHA-256. */
    private static final String RAW_TOKEN = "raw-link-token";
    private static final String TOKEN_HASH = AuthHeaders.sha256Hex(RAW_TOKEN);

    private final UserRepository users = mock(UserRepository.class);
    private final PasswordResetRequestRepository requests =
            mock(PasswordResetRequestRepository.class);
    private final RefreshTokenRepository refreshTokens = mock(RefreshTokenRepository.class);
    private final MailSender mail = mock(MailSender.class);
    private final PasswordEncoder encoder = new BCryptPasswordEncoder(4); // fast, test-only

    private final PasswordResetService service = new PasswordResetService(users, requests,
            refreshTokens, mail,
            new MailProperties("log", "no-reply@payflow.test", "http://localhost:3000",
                    null, 587, null, null),
            encoder, mock(PlatformTransactionManager.class));

    private UserAccount admin;

    @BeforeEach
    void setUp() {
        admin = new UserAccount(UUID.randomUUID(), EMAIL, encoder.encode("old-password-12"),
                Role.PLATFORM_ADMIN);
    }

    private PasswordResetRequest liveRequest(String otp) {
        return new PasswordResetRequest(admin.getId(), TOKEN_HASH,
                encoder.encode(otp), Instant.now().plus(PasswordResetService.LINK_TTL),
                Instant.now().plus(PasswordResetService.OTP_TTL));
    }

    @Test
    void unknownEmailIsSilentAndSendsNothing() {
        when(users.findByEmailIgnoreCase("nobody@payflow.test")).thenReturn(Optional.empty());

        assertThatCode(() -> service.requestReset("nobody@payflow.test"))
                .doesNotThrowAnyException();

        verify(mail, never()).send(any(), any(), any());
        verify(requests, never()).save(any());
    }

    @Test
    void knownEmailStoresHashedSecretsAndMailsOtpPlusLink() {
        when(users.findByEmailIgnoreCase(EMAIL)).thenReturn(Optional.of(admin));
        when(requests.countByUserIdAndCreatedAtAfter(eq(admin.getId()), any(Instant.class)))
                .thenReturn(0L);

        service.requestReset(EMAIL);

        ArgumentCaptor<PasswordResetRequest> saved =
                ArgumentCaptor.forClass(PasswordResetRequest.class);
        verify(requests).save(saved.capture());
        PasswordResetRequest row = saved.getValue();
        assertThat(row.getTokenHash()).hasSize(64);                 // SHA-256 hex
        assertThat(row.getOtpHash()).startsWith("$2");              // BCrypt, never plaintext
        assertThat(row.isUsed()).isFalse();
        verify(requests).supersedeActive(eq(admin.getId()), any(Instant.class));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(mail).send(eq(EMAIL), eq("PayFlow password reset"), body.capture());
        assertThat(body.getValue()).contains("One-time code");
        assertThat(body.getValue()).contains("/reset-password?token=");
    }

    @Test
    void throttledAccountSkipsMailButStaysSilent() {
        when(users.findByEmailIgnoreCase(EMAIL)).thenReturn(Optional.of(admin));
        when(requests.countByUserIdAndCreatedAtAfter(eq(admin.getId()), any(Instant.class)))
                .thenReturn((long) PasswordResetService.MAX_REQUESTS_PER_HOUR);

        assertThatCode(() -> service.requestReset(EMAIL)).doesNotThrowAnyException();

        verify(mail, never()).send(any(), any(), any());
        verify(requests, never()).save(any());
    }

    @Test
    void wrongOtpIsRejectedAndCounted() {
        PasswordResetRequest row = liveRequest("123456");
        when(requests.findByTokenHash(TOKEN_HASH)).thenReturn(Optional.of(row));
        when(requests.claimOtpAttempt(eq(row.getId()), any(Instant.class),
                eq(PasswordResetService.MAX_OTP_ATTEMPTS))).thenReturn(1);
        when(requests.findById(row.getId())).thenReturn(Optional.of(row));

        assertThatThrownBy(() -> service.verifyOtpByToken(RAW_TOKEN, "000000"))
                .isInstanceOf(ApiProblemException.class)
                .hasMessageContaining("Invalid or expired reset code");
        verify(requests).claimOtpAttempt(eq(row.getId()), any(Instant.class),
                eq(PasswordResetService.MAX_OTP_ATTEMPTS));
    }

    @Test
    void fifthWrongOtpLocksTheRequestWithRateLimited() {
        PasswordResetRequest row = liveRequest("123456");
        when(requests.findByTokenHash(TOKEN_HASH)).thenReturn(Optional.of(row));
        when(requests.claimOtpAttempt(eq(row.getId()), any(Instant.class),
                eq(PasswordResetService.MAX_OTP_ATTEMPTS))).thenReturn(1);
        when(requests.findById(row.getId())).thenAnswer(inv -> {
            row.setOtpAttemptsForTest(PasswordResetService.MAX_OTP_ATTEMPTS); // committed bump
            return Optional.of(row);
        });

        assertThatThrownBy(() -> service.verifyOtpByToken(RAW_TOKEN, "999999"))
                .isInstanceOf(ApiProblemException.class)
                .hasMessageContaining("Too many incorrect reset codes");
        verify(requests).lock(eq(row.getId()), any(Instant.class));
    }

    @Test
    void correctOtpByTokenReturnsTheSameToken() {
        PasswordResetRequest row = liveRequest("651204");
        when(requests.findByTokenHash(TOKEN_HASH)).thenReturn(Optional.of(row));
        when(requests.claimOtpAttempt(eq(row.getId()), any(Instant.class),
                eq(PasswordResetService.MAX_OTP_ATTEMPTS))).thenReturn(1);
        when(requests.markOtpVerified(eq(row.getId()), any(Instant.class))).thenReturn(1);

        PasswordResetService.OtpVerified verified = service.verifyOtpByToken(RAW_TOKEN, "651204");

        assertThat(verified.resetToken()).isEqualTo(RAW_TOKEN);
        verify(requests).markOtpVerified(eq(row.getId()), any(Instant.class));
    }

    @Test
    void expiredOtpIsRejected() {
        PasswordResetRequest row = liveRequest("418932");
        row.setOtpExpiresAtForTest(Instant.now().minus(Duration.ofSeconds(1)));
        when(requests.findByTokenHash(TOKEN_HASH)).thenReturn(Optional.of(row));
        when(requests.findById(row.getId())).thenReturn(Optional.of(row));

        assertThatThrownBy(() -> service.verifyOtpByToken(RAW_TOKEN, "418932"))
                .isInstanceOf(ApiProblemException.class)
                .hasMessageContaining("Invalid or expired reset code");
    }

    @Test
    void otpAttemptLimitIsEnforcedByAtomicAttemptReservation() {
        PasswordResetRequest row = liveRequest("418932");
        row.setOtpAttemptsForTest(PasswordResetService.MAX_OTP_ATTEMPTS);
        when(requests.findByTokenHash(TOKEN_HASH)).thenReturn(Optional.of(row));
        when(requests.claimOtpAttempt(eq(row.getId()), any(Instant.class),
                eq(PasswordResetService.MAX_OTP_ATTEMPTS))).thenReturn(0);
        when(requests.findById(row.getId())).thenReturn(Optional.of(row));

        assertThatThrownBy(() -> service.verifyOtpByToken(RAW_TOKEN, "418932"))
                .isInstanceOf(ApiProblemException.class)
                .hasMessageContaining("Too many incorrect reset codes");
    }

    @Test
    void unknownTokenIsRejected() {
        when(requests.findByTokenHash(TOKEN_HASH)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.verifyOtpByToken(RAW_TOKEN, "123456"))
                .isInstanceOf(ApiProblemException.class)
                .hasMessageContaining("Invalid or expired reset token");
    }

    @Test
    void resetRejectsShortPasswords() {
        assertThatThrownBy(() -> service.reset(RAW_TOKEN, "short"))
                .isInstanceOf(ApiProblemException.class)
                .hasMessageContaining("at least 12 characters");
        verify(requests, never()).claimForReset(any(), any());
    }

    @Test
    void resetWithoutVerifiedOtpIsRejected() {
        PasswordResetRequest row = liveRequest("418932"); // otp_verified stays false
        when(requests.findByTokenHash(TOKEN_HASH)).thenReturn(Optional.of(row));

        assertThatThrownBy(() -> service.reset(RAW_TOKEN, "new-password-12"))
                .isInstanceOf(ApiProblemException.class)
                .hasMessageContaining("Invalid or expired reset token");
        verify(requests, never()).claimForReset(any(), any());
    }

    @Test
    void resetWithExpiredLinkIsRejected() {
        PasswordResetRequest row = liveRequest("418932");
        row.setOtpVerifiedForTest(true);
        row.setExpiresAtForTest(Instant.now().minus(Duration.ofSeconds(1)));
        when(requests.findByTokenHash(TOKEN_HASH)).thenReturn(Optional.of(row));

        assertThatThrownBy(() -> service.reset(RAW_TOKEN, "new-password-12"))
                .isInstanceOf(ApiProblemException.class)
                .hasMessageContaining("Invalid or expired reset token");
    }

    @Test
    void reusedTokenIsRejectedByAtomicClaim() {
        PasswordResetRequest row = liveRequest("418932");
        row.setOtpVerifiedForTest(true);
        when(requests.findByTokenHash(TOKEN_HASH)).thenReturn(Optional.of(row));
        when(requests.claimForReset(eq(row.getId()), any(Instant.class))).thenReturn(0);

        assertThatThrownBy(() -> service.reset(RAW_TOKEN, "new-password-12"))
                .isInstanceOf(ApiProblemException.class)
                .hasMessageContaining("Invalid or expired reset token");
        verify(users, never()).save(any());
    }

    @Test
    void successfulResetChangesPasswordRevokesSessionsAndConfirmsByMail() {
        PasswordResetRequest row = liveRequest("418932");
        row.setOtpVerifiedForTest(true);
        when(requests.findByTokenHash(TOKEN_HASH)).thenReturn(Optional.of(row));
        when(requests.claimForReset(eq(row.getId()), any(Instant.class))).thenReturn(1);
        when(users.findById(admin.getId())).thenReturn(Optional.of(admin));

        service.reset(RAW_TOKEN, "brand-new-password-12");

        assertThat(encoder.matches("brand-new-password-12", admin.getPasswordHash())).isTrue();
        assertThat(encoder.matches("old-password-12", admin.getPasswordHash())).isFalse();
        verify(users).save(admin);
        verify(refreshTokens).revokeAllForUser(admin.getId());   // every session dies
        ArgumentCaptor<String> subject = ArgumentCaptor.forClass(String.class);
        verify(mail, times(1)).send(eq(EMAIL), subject.capture(), any(String.class));
        assertThat(subject.getValue()).isEqualTo("PayFlow password changed");
    }
}
