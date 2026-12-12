package com.payflow.tenancy;

import com.payflow.ledger.WalletRepository;
import org.junit.jupiter.api.Test;
import org.springframework.boot.ApplicationArguments;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class PlatformBootstrapTest {

    @Test
    void requiresExplicitAdminCredentialsBeforeSeeding() {
        OrganizationRepository organizations = mock(OrganizationRepository.class);
        UserRepository users = mock(UserRepository.class);
        WalletRepository wallets = mock(WalletRepository.class);
        PlatformBootstrap bootstrap = new PlatformBootstrap(
                new OnboardingProperties("PayFlow Platform", "admin@payflow.test", ""),
                organizations, users, wallets);
        when(users.existsByRole(Role.PLATFORM_ADMIN)).thenReturn(false);

        assertThatThrownBy(() -> bootstrap.run(mock(ApplicationArguments.class)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PAYFLOW_BOOTSTRAP_ADMIN_PASSWORD");

        verify(users).existsByRole(Role.PLATFORM_ADMIN);
        verifyNoInteractions(organizations, wallets);
        verifyNoMoreInteractions(users);
    }
}
