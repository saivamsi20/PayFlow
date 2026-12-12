package com.payflow.outbox;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** FR-5.1 SSRF controls and the dev-profile exception. */
class SsrfGuardTest {

    @Test
    void devProfileAllowsLocalhostHttp() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("dev");
        SsrfGuard guard = new SsrfGuard(env);
        assertThat(guard.isDevProfile()).isTrue();
        assertThatCode(() -> guard.requirePublic("http://localhost:9099/hooks"))
                .doesNotThrowAnyException();
    }

    @Test
    void noActiveProfileDoesNotEnableDevExceptions() {
        SsrfGuard guard = new SsrfGuard(new MockEnvironment());
        assertThat(guard.isDevProfile()).isFalse();
        assertThatThrownBy(() -> guard.requirePublic("http://localhost:9099/hooks"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void prodProfileRejectsPrivateLoopbackAndLinkLocal() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        SsrfGuard guard = new SsrfGuard(env);
        assertThat(guard.isDevProfile()).isFalse();
        // 127.0.0.1 resolves to loopback regardless of DNS
        assertThatThrownBy(() -> guard.requirePublic("http://127.0.0.1:8080/hooks"))
                .isInstanceOf(IllegalStateException.class);
        // non-https URL in prod is blocked outright
        assertThatThrownBy(() -> guard.requirePublic("http://merchant.example.com/hooks"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void unresolvableHostIsBlocked() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        SsrfGuard guard = new SsrfGuard(env);
        assertThatThrownBy(() -> guard.requirePublic("https://no-such-host-9f3a.invalid/x"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("resolve");
    }

    @Test
    void blocksIpv6UlaAndIpv4Cgnat() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        SsrfGuard guard = new SsrfGuard(env);

        assertThatThrownBy(() -> guard.requirePublic("https://[fd00:ec2::254]/hooks"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("non-public");
        assertThatThrownBy(() -> guard.requirePublic("https://100.64.0.1/hooks"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("non-public");
    }
}
