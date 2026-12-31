package com.commerceai.security;

import com.commerceai.MallEntryController;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static com.commerceai.security.AccountCredentialsRepository.Access.MERCHANT;
import static com.commerceai.security.AccountCredentialsRepository.Access.PLATFORM_ADMIN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest({SessionController.class, MallEntryController.class})
@Import(SecurityConfig.class)
class SessionSecurityTest {
    private static final String MERCHANT_SESSION = "/api/merchant/session";
    private static final String PLATFORM_SESSION = "/api/platform/session";
    private static final String PLATFORM_LOGIN = "/api/platform/login";
    private static final String PLATFORM_LOGOUT = "/api/platform/logout";
    private static final String PLATFORM_CSRF = "/api/platform/csrf";
    private static final String MERCHANT_CSRF = "/api/session/csrf";
    private static final String CHANGE_PASSWORD = MERCHANT_SESSION + "/password";
    private static final String SHOP_ID = "test-shop";
    private static final String MERCHANT_NAME = "merchant-test";
    private static final String ADMIN_NAME = "platform-test";
    private static final String TEMPORARY_PASSWORD = "Temporary-password-7";
    private static final String NEW_PASSWORD = "Local-test-password-24";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private PasswordEncoder passwords;

    @MockitoBean
    private AccountCredentialsRepository accounts;

    @Test
    void rootEntryForwardsToIndependentMallAndLegacyShopRedirectsSafely() throws Exception {
        var root = mvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("/index.html"))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andReturn();
        assertNull(root.getRequest().getSession(false));

        var preview = mvc.perform(get("/").param("preview", "merchant"))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("/index.html"))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andReturn();
        assertNull(preview.getRequest().getSession(false));

        mvc.perform(get("/").param("shop", "a")).andExpect(redirectedUrl("/index.html#shop/a"));
        mvc.perform(get("/").param("shop", "https://evil.example")).andExpect(forwardedUrl("/index.html"));
        mvc.perform(get("/").param("shop", "../admin")).andExpect(forwardedUrl("/index.html"));
        mvc.perform(get("/login")).andExpect(redirectedUrl("/live.html"));
        mvc.perform(get("/logout")).andExpect(redirectedUrl("/live.html"));
    }

    @Test
    void nonReadMethodsOnPublicMallAndShopPathsAreDeniedAndCustomerBoundaryStaysProtected() throws Exception {
        mvc.perform(post("/api/mall/home")).andExpect(status().isForbidden());
        mvc.perform(post("/api/mall/home").with(csrf())).andExpect(status().isForbidden());
        mvc.perform(put("/api/mall/shops").with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete("/api/mall/products/search").with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/api/shops/a/products")).andExpect(status().isForbidden());
        mvc.perform(post("/api/shops/a/products").with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete("/api/shops/a/products/p1/cover").with(csrf())).andExpect(status().isForbidden());

        mvc.perform(get("/api/customer/orders")).andExpect(status().isUnauthorized());

        stubCredentials(merchant(true, true, false, 0, 0), passwords.encode(NEW_PASSWORD));
        var merchantSession = login(MERCHANT_NAME, NEW_PASSWORD);
        mvc.perform(post("/api/mall/home").session(merchantSession).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/api/shops/a/products").session(merchantSession).with(csrf())).andExpect(status().isForbidden());
    }

    @Test
    void formsUseRepositoryAccountsAndSessionsRequireTheRightRole() throws Exception {
        stubAdmin();
        var operatorSession = new MockHttpSession();
        loginAdmin(operatorSession);

        mvc.perform(get(MERCHANT_CSRF))
                .andExpect(status().isOk()).andExpect(jsonPath("$.csrfToken").isString());
        mvc.perform(get(PLATFORM_SESSION)).andExpect(status().isUnauthorized());
        mvc.perform(get(PLATFORM_SESSION).session(operatorSession))
                .andExpect(status().isOk()).andExpect(jsonPath("$.username").value(ADMIN_NAME))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
        mvc.perform(get(MERCHANT_SESSION).session(operatorSession)).andExpect(status().isUnauthorized());
        mvc.perform(formLogin().user(ADMIN_NAME).password(NEW_PASSWORD)).andExpect(redirectedUrl("/live.html?error"));

        var merchant = merchant(true, true, false, 0, 0);
        stubCredentials(merchant, passwords.encode(NEW_PASSWORD));
        var merchantSession = login(MERCHANT_NAME, NEW_PASSWORD);
        mvc.perform(get(PLATFORM_SESSION).session(merchantSession)).andExpect(status().isUnauthorized());
        mvc.perform(post(PLATFORM_LOGIN).session(merchantSession)
                        .param("username", MERCHANT_NAME).param("password", NEW_PASSWORD)
                        .param("_csrf", token(PLATFORM_CSRF, merchantSession)))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(MERCHANT_SESSION).session(merchantSession).header("X-Expected-Tenant", "wrong-shop"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(MERCHANT_SESSION).session(merchantSession).header("X-Expected-Tenant", SHOP_ID))
                .andExpect(status().isOk()).andExpect(jsonPath("$.tenantId").value(SHOP_ID))
                .andExpect(jsonPath("$.shopName").value("测试店铺"));

        SecurityContext context = (SecurityContext) merchantSession.getAttribute(
                HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        assertNull(context.getAuthentication().getCredentials());
        assertNull(((AccountPrincipal) context.getAuthentication().getPrincipal()).getPassword());
    }

    @Test
    void oneBrowserKeepsBothLoginsAndEachLogoutClearsOnlyItsOwnCsrfAndAccount() throws Exception {
        stubAdmin();
        stubCredentials(merchant(true, true, false, 0, 0), passwords.encode(NEW_PASSWORD));
        var browser = new MockHttpSession();
        String initialSessionId = browser.getId();
        loginAdmin(browser);
        String platformSessionId = browser.getId();
        assertNotEquals(initialSessionId, platformSessionId);
        String platformToken = token(PLATFORM_SESSION, browser);

        loginMerchant(browser, NEW_PASSWORD);
        assertNotEquals(platformSessionId, browser.getId());
        String merchantToken = token(MERCHANT_SESSION, browser);
        mvc.perform(post(PLATFORM_LOGOUT).session(browser).param("_csrf", merchantToken)).andExpect(status().isForbidden());
        mvc.perform(post("/logout").session(browser).param("_csrf", platformToken)).andExpect(status().isForbidden());
        bothSignedIn(browser);

        mvc.perform(post(PLATFORM_LOGOUT).session(browser).param("_csrf", platformToken)).andExpect(status().isNoContent());
        mvc.perform(get(PLATFORM_SESSION).session(browser)).andExpect(status().isUnauthorized());
        mvc.perform(get(MERCHANT_SESSION).session(browser)).andExpect(status().isOk());

        loginAdmin(browser);
        bothSignedIn(browser);
        mvc.perform(post("/logout").session(browser).param("_csrf", merchantToken)).andExpect(redirectedUrl("/live.html?logout"));
        mvc.perform(get(MERCHANT_SESSION).session(browser)).andExpect(status().isUnauthorized());
        mvc.perform(get(PLATFORM_SESSION).session(browser)).andExpect(status().isOk());
    }

    @Test
    void passwordChangeBlocksMerchantOperationsAndExpiresEveryOldLogin() throws Exception {
        stubAdmin();
        var merchant = merchant(true, true, true, 5, 2);
        stubCredentials(merchant, passwords.encode(TEMPORARY_PASSWORD));
        var first = new MockHttpSession();
        loginAdmin(first);
        loginMerchant(first, TEMPORARY_PASSWORD);
        var otherBrowser = login(MERCHANT_NAME, TEMPORARY_PASSWORD);
        mvc.perform(get(MERCHANT_SESSION).session(first)).andExpect(status().isOk())
                .andExpect(jsonPath("$.mustChangePassword").value(true));
        mvc.perform(get("/api/merchant/products").session(first)).andExpect(status().isForbidden());
        mvc.perform(post(CHANGE_PASSWORD).session(first).contentType(MediaType.APPLICATION_JSON)
                .content(passwordJson(NEW_PASSWORD))).andExpect(status().isForbidden());
        mvc.perform(post(CHANGE_PASSWORD).session(first).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(passwordJson(TEMPORARY_PASSWORD))).andExpect(status().isBadRequest());

        var identity = new MerchantIdentity(MERCHANT_NAME, SHOP_ID, "测试店铺", true, 5, 2);
        when(accounts.replacePassword(eq(identity), any(String.class))).thenReturn(true);
        mvc.perform(post(CHANGE_PASSWORD).session(first).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(passwordJson(NEW_PASSWORD))).andExpect(status().isNoContent());
        mvc.perform(get(MERCHANT_SESSION).session(first)).andExpect(status().isUnauthorized());
        mvc.perform(get(PLATFORM_SESSION).session(first)).andExpect(status().isOk());

        var savedHash = ArgumentCaptor.forClass(String.class);
        verify(accounts).replacePassword(eq(identity), savedHash.capture());
        assertTrue(passwords.matches(NEW_PASSWORD, savedHash.getValue()));
        stubCredentials(merchant(true, true, false, 6, 2), savedHash.getValue());

        mvc.perform(get(MERCHANT_SESSION).session(otherBrowser)).andExpect(status().isUnauthorized());
        mvc.perform(formLogin().user(MERCHANT_NAME).password(TEMPORARY_PASSWORD)).andExpect(redirectedUrl("/live.html?error"));
        var newSession = login(MERCHANT_NAME, NEW_PASSWORD);
        mvc.perform(get(MERCHANT_SESSION).session(newSession)).andExpect(status().isOk())
                .andExpect(jsonPath("$.mustChangePassword").value(false));
    }

    @Test
    void shopAndAccountVersionIncrementsPreventOldSessionsFromReviving() throws Exception {
        stubAdmin();
        String hash = passwords.encode(NEW_PASSWORD);
        stubCredentials(merchant(true, true, false, 0, 0), hash);
        var beforeShopStop = login(MERCHANT_NAME, NEW_PASSWORD);
        loginAdmin(beforeShopStop);
        stubCredentials(merchant(true, false, false, 0, 1), hash);
        mvc.perform(formLogin().user(MERCHANT_NAME).password(NEW_PASSWORD)).andExpect(redirectedUrl("/live.html?error"));
        stubCredentials(merchant(true, true, false, 0, 2), hash);
        mvc.perform(get(MERCHANT_SESSION).session(beforeShopStop)).andExpect(status().isUnauthorized());
        mvc.perform(get(PLATFORM_SESSION).session(beforeShopStop)).andExpect(status().isOk());

        var beforeAccountStop = login(MERCHANT_NAME, NEW_PASSWORD);
        stubCredentials(merchant(false, true, false, 1, 2), hash);
        mvc.perform(formLogin().user(MERCHANT_NAME).password(NEW_PASSWORD)).andExpect(redirectedUrl("/live.html?error"));
        stubCredentials(merchant(true, true, false, 2, 2), hash);
        mvc.perform(get(MERCHANT_SESSION).session(beforeAccountStop)).andExpect(status().isUnauthorized());
        mvc.perform(get(MERCHANT_SESSION).session(login(MERCHANT_NAME, NEW_PASSWORD))).andExpect(status().isOk());
    }

    @Test
    void unapprovedMerchantsCanSignInButAreBlockedFromShopBusinessEndpointsAndLazyRefreshOnShopBind() throws Exception {
        String hash = passwords.encode("123456");
        var unlinked = new AccountCredentialsRepository.Access(MERCHANT_NAME, null, null,
                MERCHANT, true, false, false, 0, 0, null, null);
        stubCredentials(unlinked, hash);

        // 支持大小写归一化登录与短密码（123456）
        var session = login("Merchant-Test", "123456");
        mvc.perform(get(MERCHANT_SESSION).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value(MERCHANT_NAME))
                .andExpect(jsonPath("$.tenantId").isEmpty())
                .andExpect(jsonPath("$.approvalStatus").value("none"))
                .andExpect(jsonPath("$.shopReady").value(false));

        // 传入不匹配的 X-Expected-Tenant 返回 401 但不销毁未开店会话
        mvc.perform(get(MERCHANT_SESSION).session(session).header("X-Expected-Tenant", "some-shop"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(MERCHANT_SESSION).session(session)).andExpect(status().isOk());

        // 未开店状态拦截全部店铺业务接口，返回 RFC 7807 403 + no-store
        for (String path : new String[]{
                "/api/merchant/products", "/api/merchant/orders", "/api/merchant/after-sales",
                "/api/merchant/support", "/api/merchant/support/events", "/api/merchant/assistant"}) {
            mvc.perform(get(path).session(session))
                    .andExpect(status().isForbidden())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(header().string(HttpHeaders.CONTENT_TYPE, org.hamcrest.Matchers.containsString("application/problem+json")))
                    .andExpect(jsonPath("$.status").value(403))
                    .andExpect(jsonPath("$.detail").isNotEmpty());
        }

        // 未开店商家仍可主动改密（仍保留 8 位下限）
        mvc.perform(post(CHANGE_PASSWORD).session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"currentPassword":"123456","password":"short"}
                                """))
                .andExpect(status().isBadRequest());

        // 模拟另一标签页提交开店申请进入 pending（access_version 仍为 0），当前旧会话应懒刷新不掉线
        var pending = new AccountCredentialsRepository.Access(MERCHANT_NAME, SHOP_ID, "测试小店",
                MERCHANT, true, false, false, 0, 0, "pending", null);
        stubCredentials(pending, hash);
        mvc.perform(get(MERCHANT_SESSION).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value(SHOP_ID))
                .andExpect(jsonPath("$.approvalStatus").value("pending"))
                .andExpect(jsonPath("$.shopReady").value(false));
        SecurityContext refreshedContext = (SecurityContext) session.getAttribute(
                HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        assertNull(refreshedContext.getAuthentication().getCredentials());
        assertNull(((AccountPrincipal) refreshedContext.getAuthentication().getPrincipal()).getPassword());

        // pending 与 rejected 状态仍拦截业务接口返回 403
        mvc.perform(get("/api/merchant/products").session(session)).andExpect(status().isForbidden());
        var rejected = new AccountCredentialsRepository.Access(MERCHANT_NAME, SHOP_ID, "测试小店",
                MERCHANT, true, false, false, 0, 0, "rejected", "店铺名称不规范");
        stubCredentials(rejected, hash);
        mvc.perform(get(MERCHANT_SESSION).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.approvalStatus").value("rejected"))
                .andExpect(jsonPath("$.reviewReason").value("店铺名称不规范"))
                .andExpect(jsonPath("$.shopReady").value(false));
        mvc.perform(get("/api/merchant/orders").session(session)).andExpect(status().isForbidden());

        // 审核通过且不递增 access_version：同一会话无缝刷新为 shopReady=true
        var approved = new AccountCredentialsRepository.Access(MERCHANT_NAME, SHOP_ID, "测试小店",
                MERCHANT, true, true, false, 0, 0, "approved", null);
        stubCredentials(approved, hash);
        mvc.perform(get(MERCHANT_SESSION).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.approvalStatus").value("approved"))
                .andExpect(jsonPath("$.shopReady").value(true));
        assertEquals(MERCHANT_NAME, ((AccountPrincipal) refreshedContext.getAuthentication().getPrincipal()).getUsername());
    }

    private static AccountCredentialsRepository.Access merchant(boolean enabled, boolean shopEnabled, boolean temporary,
                                                                long version, long shopVersion) {
        return new AccountCredentialsRepository.Access(MERCHANT_NAME, SHOP_ID, "测试店铺", MERCHANT,
                enabled, shopEnabled, temporary, version, shopVersion);
    }

    private void stubCredentials(AccountCredentialsRepository.Access access, String hash) {
        when(accounts.findCredentials(access.username())).thenReturn(Optional.of(
                new AccountCredentialsRepository.Credentials(access, hash)));
        when(accounts.findAccess(access.username())).thenReturn(Optional.of(access));
    }

    private void stubAdmin() {
        var admin = new AccountCredentialsRepository.Access(ADMIN_NAME, null, null,
                PLATFORM_ADMIN, true, false, false, 0, 0);
        stubCredentials(admin, passwords.encode(NEW_PASSWORD));
    }

    private void loginAdmin(MockHttpSession browser) throws Exception {
        mvc.perform(post(PLATFORM_LOGIN).with(browserSession(browser)).param("username", ADMIN_NAME).param("password", NEW_PASSWORD)
                        .param("_csrf", token(PLATFORM_CSRF, browser)))
                .andExpect(status().isNoContent());
    }

    private void loginMerchant(MockHttpSession browser, String password) throws Exception {
        mvc.perform(post("/login").with(browserSession(browser)).param("username", MERCHANT_NAME).param("password", password)
                        .param("_csrf", token(MERCHANT_CSRF, browser)))
                .andExpect(redirectedUrl("/live.html"));
    }

    private void bothSignedIn(MockHttpSession browser) throws Exception {
        mvc.perform(get(PLATFORM_SESSION).session(browser)).andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value(ADMIN_NAME));
        mvc.perform(get(MERCHANT_SESSION).session(browser)).andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value(SHOP_ID));
    }

    private static RequestPostProcessor browserSession(MockHttpSession browser) {
        return request -> {
            request.setSession(browser);
            request.setRequestedSessionId(browser.getId());
            request.setRequestedSessionIdValid(true);
            return request;
        };
    }

    private String token(String path, MockHttpSession browser) throws Exception {
        var response = mvc.perform(get(path).session(browser)).andExpect(status().isOk()).andReturn().getResponse();
        return JsonPath.read(response.getContentAsString(StandardCharsets.UTF_8), "$.csrfToken");
    }

    private MockHttpSession login(String username, String password) throws Exception {
        var session = (MockHttpSession) mvc.perform(formLogin().user(username).password(password))
                .andExpect(redirectedUrl("/live.html")).andReturn().getRequest().getSession(false);
        assertNotNull(session);
        return session;
    }

    private static String passwordJson(String password) {
        return """
                {"password":"%s"}
                """.formatted(password);
    }
}
