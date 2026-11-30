package com.commerceai.platform;

import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class PlatformBootstrapTest {
    private final PlatformRepository repository = mock(PlatformRepository.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final MockEnvironment environment = new MockEnvironment();
    private final PlatformBootstrap bootstrap = new PlatformBootstrap(repository, encoder, environment);

    @Test
    void defaultStartupOnlyCreatesConfiguredPlatformAdmin() {
        environment.setProperty("XINGHE_PLATFORM_ADMIN_USERNAME", "platform-owner");
        environment.setProperty("XINGHE_PLATFORM_ADMIN_PASSWORD", "test-admin-password");
        when(encoder.encode("test-admin-password")).thenReturn("admin-hash");
        when(repository.lockAccountRole("platform-owner")).thenReturn(Optional.of("PLATFORM_ADMIN"));

        bootstrap.run(new DefaultApplicationArguments());

        verify(repository).accountRole("platform-owner");
        verify(repository).initializeAccount("platform-owner", null, "PLATFORM_ADMIN", "admin-hash");
        verify(repository).lockAccountRole("platform-owner");
        verifyNoMoreInteractions(repository);
    }

    @Test
    void demoProfileCreatesMissingMerchantAndPreservesExistingAccount() {
        environment.setActiveProfiles("demo");
        when(repository.accountRole("merchant-a")).thenReturn(Optional.of("MERCHANT"));
        when(encoder.encode("demo-b")).thenReturn("merchant-hash");

        bootstrap.run(new DefaultApplicationArguments());

        verify(repository).initializeShop("a", "青屿文具");
        verify(repository).initializeShop("b", "山岚杂货");
        verify(repository).accountRole("merchant-a");
        verify(repository).accountRole("merchant-b");
        verify(repository).initializeAccount("merchant-b", "b", "MERCHANT", "merchant-hash");
        verifyNoMoreInteractions(repository);
    }
}
