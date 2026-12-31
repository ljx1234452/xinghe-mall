package com.commerceai.platform;

import com.commerceai.security.AccountCredentialsRepository;
import com.commerceai.security.SecurityConfig;
import com.commerceai.security.SecurityFixtures;
import com.commerceai.security.SessionController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.Optional;

import static com.commerceai.security.AccountCredentialsRepository.Access.MERCHANT;
import static com.commerceai.security.AccountCredentialsRepository.Access.PLATFORM_ADMIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest({MerchantOnboardingController.class, PlatformController.class, SessionController.class})
@Import(SecurityConfig.class)
class MerchantOnboardingControllerTest {
    @Autowired private MockMvc mvc;
    @Autowired private PasswordEncoder passwords;
    @MockitoBean private MerchantOnboardingService onboarding;
    @MockitoBean private PlatformService platform;
    @MockitoBean private AccountCredentialsRepository accounts;

    @Test
    void registerIsPublicWithCsrfAndReturns201NoStore() throws Exception {
        when(onboarding.register("seller-test", "123456"))
                .thenReturn(new MerchantOnboardingService.RegisteredMerchant("seller-test"));

        mvc.perform(post("/api/merchant/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"seller-test","password":"123456"}
                                """))
                .andExpect(status().isForbidden());

        var result = mvc.perform(post("/api/merchant/register").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"seller-test","password":"123456"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.username").value("seller-test"))
                .andReturn();
        // 注册不自动登录
        assertThat(result.getRequest().getSession(false)).isNull();
    }

    @Test
    void applyShopRefreshesPrincipalWithErasedCredentialsOnlyAfterSuccess() throws Exception {
        String hash = passwords.encode("123456");
        var unlinked = new AccountCredentialsRepository.Access("seller-test", null, null,
                MERCHANT, true, false, false, 0, 0, null, null);
        SecurityFixtures.stubCredentials(accounts, unlinked, hash);

        var session = (MockHttpSession) mvc.perform(formLogin().user("seller-test").password("123456"))
                .andExpect(redirectedUrl("/live.html"))
                .andReturn().getRequest().getSession(false);
        assertThat(session).isNotNull();

        // 失败（409）时不刷新 Session Principal
        when(onboarding.applyShop("seller-test", "taken", "重名店"))
                .thenThrow(PlatformError.conflict("shopId", "该店铺编号已存在。"));
        mvc.perform(post("/api/merchant/onboarding/shop").session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"shopId":"taken","shopName":"重名店"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.fieldErrors.shopId").isNotEmpty());

        // 成功后事务外回写新 Principal 且擦除凭据
        var pending = new AccountCredentialsRepository.Access("seller-test", "test-shop", "测试小店",
                MERCHANT, true, false, false, 0, 0, "pending", null);
        when(onboarding.applyShop("seller-test", "test-shop", "测试小店")).thenAnswer(invocation -> {
            when(accounts.findAccess("seller-test")).thenReturn(Optional.of(pending));
            return new MerchantOnboardingService.OnboardingState("seller-test", "pending", "test-shop", "测试小店", false, null, null);
        });

        mvc.perform(post("/api/merchant/onboarding/shop").session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"shopId":"test-shop","shopName":"测试小店"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.shopId").value("test-shop"))
                .andExpect(jsonPath("$.approvalStatus").value("pending"));

        SecurityContext context = (SecurityContext) session.getAttribute(
                HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        assertThat(context.getAuthentication().getCredentials()).isNull();
        assertThat(((UserDetails) context.getAuthentication().getPrincipal()).getPassword()).isNull();

        // 携带新 X-Expected-Tenant 访问会话接口成功，不掉线
        mvc.perform(get("/api/merchant/session").session(session).header("X-Expected-Tenant", "test-shop"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value("test-shop"))
                .andExpect(jsonPath("$.approvalStatus").value("pending"));
    }

    @Test
    void resubmitRejectsUnlinkedMerchantAndPlatformReviewEndpointsRequirePlatformAdmin() throws Exception {
        String hash = passwords.encode("123456");
        var unlinked = new AccountCredentialsRepository.Access("seller-only", null, null,
                MERCHANT, true, false, false, 0, 0, null, null);
        SecurityFixtures.stubCredentials(accounts, unlinked, hash);

        var merchantSession = (MockHttpSession) mvc.perform(formLogin().user("seller-only").password("123456"))
                .andExpect(redirectedUrl("/live.html"))
                .andReturn().getRequest().getSession(false);

        mvc.perform(put("/api/merchant/onboarding/shop").session(merchantSession).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"shopName":"新店名"}
                                """))
                .andExpect(status().isConflict());

        // 商家调用平台审核接口被拒绝（401）
        mvc.perform(post("/api/platform/shops/test-shop/approve").session(merchantSession).with(csrf()))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/platform/shops/test-shop/reject").session(merchantSession).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"无权\"}"))
                .andExpect(status().isUnauthorized());

        // 平台管理员正常审核
        var admin = new AccountCredentialsRepository.Access("platform-admin", null, null,
                PLATFORM_ADMIN, true, false, false, 0, 0, null, null);
        String adminHash = passwords.encode("admin-password-123");
        SecurityFixtures.stubCredentials(accounts, admin, adminHash);
        var adminSession = new MockHttpSession();
        var csrfRes = mvc.perform(get("/api/platform/csrf").session(adminSession)).andExpect(status().isOk()).andReturn();
        String csrfToken = com.jayway.jsonpath.JsonPath.read(csrfRes.getResponse().getContentAsString(), "$.csrfToken");
        mvc.perform(post("/api/platform/login").session(adminSession)
                        .param("username", "platform-admin").param("password", "admin-password-123").param("_csrf", csrfToken))
                .andExpect(status().isNoContent());

        var approved = new PlatformService.Shop("test-shop", "测试小店", "enabled", "approved",
                null, "platform-admin", Instant.now(), "seller-test", Instant.now(), null);
        when(platform.approveShop("test-shop", "platform-admin")).thenReturn(approved);
        var csrfRes2 = mvc.perform(get("/api/platform/csrf").session(adminSession)).andExpect(status().isOk()).andReturn();
        String csrfHeader = com.jayway.jsonpath.JsonPath.read(csrfRes2.getResponse().getContentAsString(), "$.csrfHeader");
        String csrfToken2 = com.jayway.jsonpath.JsonPath.read(csrfRes2.getResponse().getContentAsString(), "$.csrfToken");
        mvc.perform(post("/api/platform/shops/test-shop/approve").session(adminSession).header(csrfHeader, csrfToken2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.approvalStatus").value("approved"));
    }
}
