package com.payflow.outbox;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecretCryptoTest {

    @Test
    void missingKeyIsRejectedWithoutExplicitLocalProfile() {
        assertThatThrownBy(() -> new SecretCrypto("", new MockEnvironment()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("required outside dev/test");
    }

    @Test
    void explicitTestProfileUsesFallbackKey() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("test");
        SecretCrypto crypto = new SecretCrypto("", environment);

        assertThat(crypto.decrypt(crypto.encrypt("secret"))).isEqualTo("secret");
    }
}
