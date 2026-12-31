package com.commerceai.platform;

import com.commerceai.product.PublicCatalogChanged;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MerchantOnboardingServiceTest {
    private final PlatformRepository repository = mock(PlatformRepository.class);
    private final PasswordEncoder encoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final MerchantOnboardingService onboarding = new MerchantOnboardingService(repository, encoder);
    private final PlatformService platform = new PlatformService(repository, encoder, events);

    @Test
    void registerAcceptsShortNonBlankPasswordAndRejectsInvalidOrDuplicateInput() {
        var created = onboarding.register("Seller-Test", "123456");
        assertThat(created.username()).isEqualTo("seller-test");
        verify(repository).insertSelfRegisteredMerchant(eq("seller-test"), any(String.class));

        assertThatThrownBy(() -> onboarding.register("seller-blank", "   "))
                .isInstanceOf(PlatformError.class)
                .extracting(error -> ((PlatformError) error).problem().getStatus())
                .isEqualTo(400);

        assertThatThrownBy(() -> onboarding.register("seller-long", "a".repeat(73)))
                .isInstanceOf(PlatformError.class)
                .extracting(error -> ((PlatformError) error).problem().getStatus())
                .isEqualTo(400);

        assertThatThrownBy(() -> onboarding.register("ab", "123456"))
                .isInstanceOf(PlatformError.class)
                .extracting(error -> ((PlatformError) error).problem().getStatus())
                .isEqualTo(400);

        doThrow(new DuplicateKeyException("dup"))
                .when(repository).insertSelfRegisteredMerchant(eq("seller-dup"), any(String.class));
        assertThatThrownBy(() -> onboarding.register("seller-dup", "123456"))
                .isInstanceOf(PlatformError.class)
                .extracting(error -> ((PlatformError) error).problem().getStatus())
                .isEqualTo(409);
    }

    @Test
    void applyShopGuardsSingleShopPerMerchantAndDuplicateShopId() {
        when(repository.lockMerchantAccount("seller-1"))
                .thenReturn(Optional.of(new PlatformRepository.LockedMerchantAccount("seller-1", null)));
        when(repository.bindMerchantShop("seller-1", "test-shop")).thenReturn(1);
        when(repository.findOnboarding("seller-1")).thenReturn(Optional.of(
                new PlatformRepository.OnboardingRecord("seller-1", "pending", "test-shop", "测试小店", false, null, null)));

        var state = onboarding.applyShop("seller-1", "Test-Shop", "测试小店");
        assertThat(state.shopId()).isEqualTo("test-shop");
        assertThat(state.approvalStatus()).isEqualTo("pending");
        assertThat(state.shopReady()).isFalse();
        verify(repository).insertPendingShop("test-shop", "测试小店");

        when(repository.lockMerchantAccount("seller-bound"))
                .thenReturn(Optional.of(new PlatformRepository.LockedMerchantAccount("seller-bound", "existing-shop")));
        assertThatThrownBy(() -> onboarding.applyShop("seller-bound", "another-shop", "二店"))
                .isInstanceOf(PlatformError.class)
                .extracting(error -> ((PlatformError) error).problem().getStatus())
                .isEqualTo(409);

        when(repository.lockMerchantAccount("seller-2"))
                .thenReturn(Optional.of(new PlatformRepository.LockedMerchantAccount("seller-2", null)));
        doThrow(new DuplicateKeyException("dup")).when(repository).insertPendingShop("taken-shop", "重名店");
        assertThatThrownBy(() -> onboarding.applyShop("seller-2", "taken-shop", "重名店"))
                .isInstanceOf(PlatformError.class)
                .extracting(error -> ((PlatformError) error).problem().getStatus())
                .isEqualTo(409);
    }

    @Test
    void resubmitRequiresRejectedStatusAndUpdatesNameOnly() {
        assertThatThrownBy(() -> onboarding.resubmitShop("seller-1", null, "新店名"))
                .isInstanceOf(PlatformError.class)
                .extracting(error -> ((PlatformError) error).problem().getStatus())
                .isEqualTo(409);

        when(repository.lockShopApprovalStatus("pending-shop")).thenReturn(Optional.of("pending"));
        assertThatThrownBy(() -> onboarding.resubmitShop("seller-1", "pending-shop", "新店名"))
                .isInstanceOf(PlatformError.class)
                .extracting(error -> ((PlatformError) error).problem().getStatus())
                .isEqualTo(409);

        when(repository.lockShopApprovalStatus("rejected-shop")).thenReturn(Optional.of("rejected"));
        when(repository.resubmitRejectedShop("rejected-shop", "整改后小店")).thenReturn(1);
        when(repository.findOnboarding("seller-1")).thenReturn(Optional.of(
                new PlatformRepository.OnboardingRecord("seller-1", "pending", "rejected-shop", "整改后小店", false, null, null)));

        var resubmitted = onboarding.resubmitShop("seller-1", "rejected-shop", "整改后小店");
        assertThat(resubmitted.approvalStatus()).isEqualTo("pending");
        assertThat(resubmitted.shopName()).isEqualTo("整改后小店");
        assertThat(resubmitted.reviewReason()).isNull();
    }

    @Test
    void platformApprovalAndStatusGuardsEnforceStrictStateTransitions() {
        var pending = new PlatformService.Shop("s1", "待审小店", "disabled", "pending", null, null, null, null, Instant.now(), null);
        var approved = new PlatformService.Shop("s1", "待审小店", "enabled", "approved", null, "admin", Instant.now(), "seller-1", Instant.now(), null);
        var rejected = new PlatformService.Shop("s2", "驳回小店", "disabled", "rejected", "信息不完整", "admin", Instant.now(), "seller-2", Instant.now(), null);

        // P0-5: changeShopStatus 在幂等短路之前拦截非 approved 店铺（即使是 status=disabled 也要返 409）
        when(repository.shop("s1", true)).thenReturn(Optional.of(pending));
        assertThatThrownBy(() -> platform.changeShopStatus("s1", "disabled", "停用原因", "admin"))
                .isInstanceOf(PlatformError.class)
                .extracting(error -> ((PlatformError) error).problem().getStatus())
                .isEqualTo(409);
        assertThatThrownBy(() -> platform.changeShopStatus("s1", "enabled", "", "admin"))
                .isInstanceOf(PlatformError.class)
                .extracting(error -> ((PlatformError) error).problem().getStatus())
                .isEqualTo(409);

        when(repository.shop("s2", true)).thenReturn(Optional.of(rejected));
        assertThatThrownBy(() -> platform.changeShopStatus("s2", "disabled", "停用原因", "admin"))
                .isInstanceOf(PlatformError.class)
                .extracting(error -> ((PlatformError) error).problem().getStatus())
                .isEqualTo(409);

        // approve pending shop -> publishes PublicCatalogChanged & records shop_approved
        when(repository.approveShop("s1", "admin")).thenReturn(1);
        when(repository.shop("s1", false)).thenReturn(Optional.of(approved));
        var result = platform.approveShop("s1", "admin");
        assertThat(result.approvalStatus()).isEqualTo("approved");
        verify(repository).recordOperation("shop_approved", "s1", "admin", null);
        verify(events).publishEvent(new PublicCatalogChanged("s1"));

        // reject requires non-blank reason <= 200 code points
        assertThatThrownBy(() -> platform.rejectShop("s1", "   ", "admin"))
                .isInstanceOf(PlatformError.class)
                .extracting(error -> ((PlatformError) error).problem().getStatus())
                .isEqualTo(400);
        assertThatThrownBy(() -> platform.rejectShop("s1", "原".repeat(201), "admin"))
                .isInstanceOf(PlatformError.class)
                .extracting(error -> ((PlatformError) error).problem().getStatus())
                .isEqualTo(400);
        verify(repository, never()).rejectShop(eq("s1"), any(), any());
    }
}
