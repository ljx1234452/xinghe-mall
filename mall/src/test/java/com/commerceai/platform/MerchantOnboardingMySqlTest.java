package com.commerceai.platform;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIfEnvironmentVariable(named = "XINGHE_TEST_DB_PASSWORD", matches = ".+")
@ActiveProfiles("demo")
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:${XINGHE_TEST_DB_PORT:3307}/xinghe_mall_test"
                + "?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true",
        "spring.datasource.username=xinghe_test",
        "spring.datasource.password=${XINGHE_TEST_DB_PASSWORD}",
        "XINGHE_PLATFORM_ADMIN_USERNAME=platform-test-owner",
        "XINGHE_PLATFORM_ADMIN_PASSWORD=local-test-admin-password"
})
@AutoConfigureMockMvc
@Transactional
class MerchantOnboardingMySqlTest {
    private static final String ADMIN = "platform-test-owner";
    private static final String ADMIN_PASSWORD = "local-test-admin-password";
    private static final String MERCHANT_CSRF = "/api/session/csrf";
    private static final String PLATFORM_CSRF = "/api/platform/csrf";
    private static final String CUSTOMER_CSRF = "/api/customer/csrf";

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void fullMerchantOnboardingApprovalRejectionAndResubmissionLifecycle() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String seller = "seller-" + suffix;
        String shopId = "shop-" + suffix;
        String shopName = "测试小店" + suffix;

        // 1. 访客自助注册（支持 123456；纯空白密码 400；重复账号 409）
        var guest = new MockHttpSession();
        mvc.perform(post("/api/merchant/register").session(guest).with(csrfHeader(MERCHANT_CSRF, guest))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","password":"   "}
                                """.formatted(seller)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.password").isNotEmpty());

        mvc.perform(post("/api/merchant/register").session(guest).with(csrfHeader(MERCHANT_CSRF, guest))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","password":"123456"}
                                """.formatted(seller)))
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.username").value(seller));

        mvc.perform(post("/api/merchant/register").session(guest).with(csrfHeader(MERCHANT_CSRF, guest))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","password":"123456"}
                                """.formatted(seller)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.fieldErrors.username").isNotEmpty());

        // 2. 未开店商家可正常登录，在平台商家账号列表可见（shopId=null），且全部业务接口返回 403
        var merchant = merchantLogin(seller, "123456");
        var secondTab = merchantLogin(seller, "123456");
        mvc.perform(get("/api/merchant/session").session(merchant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value(seller))
                .andExpect(jsonPath("$.tenantId").value(nullValue()))
                .andExpect(jsonPath("$.approvalStatus").value("none"))
                .andExpect(jsonPath("$.shopReady").value(false));
        mvc.perform(get("/api/merchant/onboarding").session(merchant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.approvalStatus").value("none"))
                .andExpect(jsonPath("$.shopReady").value(false));

        for (String endpoint : List.of(
                "/api/merchant/products",
                "/api/merchant/orders",
                "/api/merchant/after-sales",
                "/api/merchant/support",
                "/api/merchant/assistant")) {
            mvc.perform(get(endpoint).session(merchant))
                    .andExpect(status().isForbidden())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(header().string(HttpHeaders.CONTENT_TYPE, containsString("application/problem+json")));
        }

        // 未开店商家在 A 端账号表可见
        var admin = platformLogin(new MockHttpSession());
        mvc.perform(get("/api/platform/accounts").param("q", seller).session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].username").value(seller))
                .andExpect(jsonPath("$[0].shopId").value(nullValue()));

        // 未开店商家可正常改密（覆盖 shop_id IS NULL 双分支 SQL）
        mvc.perform(post("/api/merchant/session/password").session(merchant).with(csrfHeader(MERCHANT_CSRF, merchant))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"currentPassword":"123456","password":"new-password-88"}
                                """))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/merchant/session").session(secondTab)).andExpect(status().isUnauthorized());

        // 用新密码重新登录并模拟双标签页
        merchant = merchantLogin(seller, "new-password-88");
        secondTab = merchantLogin(seller, "new-password-88");

        // 3. 提交开店申请（重复编号 409；成功进入 pending 且双标签页无缝演进不掉线）
        mvc.perform(post("/api/merchant/onboarding/shop").session(merchant).with(csrfHeader(MERCHANT_CSRF, merchant))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"shopId":"a","shopName":"重复编号店铺"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.fieldErrors.shopId").isNotEmpty());

        mvc.perform(post("/api/merchant/onboarding/shop").session(merchant).with(csrfHeader(MERCHANT_CSRF, merchant))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"shopId":"%s","shopName":"%s"}
                                """.formatted(shopId, shopName)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.shopId").value(shopId))
                .andExpect(jsonPath("$.approvalStatus").value("pending"))
                .andExpect(jsonPath("$.shopReady").value(false));

        // 当前标签与另一旧标签均不掉线且可见 pending 状态
        mvc.perform(get("/api/merchant/session").session(merchant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value(shopId))
                .andExpect(jsonPath("$.approvalStatus").value("pending"))
                .andExpect(jsonPath("$.shopReady").value(false));
        mvc.perform(get("/api/merchant/session").session(secondTab))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value(shopId))
                .andExpect(jsonPath("$.approvalStatus").value("pending"));

        // 重复提交开店返回 409
        mvc.perform(post("/api/merchant/onboarding/shop").session(merchant).with(csrfHeader(MERCHANT_CSRF, merchant))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"shopId":"other-%s","shopName":"二店"}
                                """.formatted(suffix)))
                .andExpect(status().isConflict());

        // 4. 数据库 CHECK 约束兜底：pending 店铺不可置 enabled=TRUE
        assertThatThrownBy(() -> jdbc.update("UPDATE platform_shop SET enabled = TRUE WHERE id = ?", shopId))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("platform_shop_approval_enabled_check");

        // 5. 待审核店铺：A 端待审核筛选可见、不可用 PUT /status 绕过（409）、C 端全路径不可见、商家调平台审核返 401
        mvc.perform(get("/api/platform/shops").param("approvalStatus", "pending").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem(shopId)))
                .andExpect(jsonPath("$[?(@.id=='%s')].merchantUsername".formatted(shopId), hasItem(seller)));

        mvc.perform(put("/api/platform/shops/{id}/status", shopId).session(admin).with(csrfHeader(PLATFORM_CSRF, admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"enabled\",\"reason\":\"\"}"))
                .andExpect(status().isConflict());
        mvc.perform(put("/api/platform/shops/{id}/status", shopId).session(admin).with(csrfHeader(PLATFORM_CSRF, admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"disabled\",\"reason\":\"停用尝试\"}"))
                .andExpect(status().isConflict());

        // 商家越权审核：携平台 CSRF 令牌被鉴权拦截返 401，携商家 CSRF 令牌被作用域隔离拦截返 403
        mvc.perform(post("/api/platform/shops/{id}/approve", shopId).session(merchant).with(csrfHeader(PLATFORM_CSRF, merchant)))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/platform/shops/{id}/reject", shopId).session(merchant).with(csrfHeader(PLATFORM_CSRF, merchant))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"无权\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/platform/shops/{id}/approve", shopId).session(merchant).with(csrfHeader(MERCHANT_CSRF, merchant)))
                .andExpect(status().isForbidden());

        // C 端不可见（店铺列表、商城首页、全部店铺、全站搜索、单店目录、智能客服店铺状态）
        mvc.perform(get("/api/shops")).andExpect(status().isOk()).andExpect(jsonPath("$[*].id", not(hasItem(shopId))));
        mvc.perform(get("/api/mall/home")).andExpect(status().isOk()).andExpect(jsonPath("$.featuredShops[*].id", not(hasItem(shopId))));
        mvc.perform(get("/api/mall/shops").param("q", shopName)).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get("/api/shops/{id}/products", shopId)).andExpect(status().isNotFound());
        var customer = registerAndLoginCustomer("buyer-" + suffix);
        mvc.perform(get("/api/customer/assistant/shop").param("shopId", shopId).session(customer))
                .andExpect(status().isNotFound());

        // 6. 平台审核通过：不递增 access_version，写入 shop_approved 审计，商家免重登无缝生效，C 端立即可见
        mvc.perform(post("/api/platform/shops/{id}/approve", shopId).session(admin).with(csrfHeader(PLATFORM_CSRF, admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.approvalStatus").value("approved"))
                .andExpect(jsonPath("$.status").value("enabled"))
                .andExpect(jsonPath("$.reviewedBy").value(ADMIN))
                .andExpect(jsonPath("$.reviewedAt").isNotEmpty());

        assertThat(jdbc.queryForObject("SELECT access_version FROM platform_shop WHERE id = ?", Long.class, shopId)).isZero();
        assertThat(jdbc.queryForList("SELECT operation FROM platform_audit WHERE target = ? ORDER BY id", String.class, shopId))
                .contains("shop_approved");

        // 商家无需重新登录，直接进入完整后台并发布商品
        mvc.perform(get("/api/merchant/session").session(merchant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.approvalStatus").value("approved"))
                .andExpect(jsonPath("$.shopReady").value(true));
        var createdProduct = mvc.perform(post("/api/merchant/products").session(merchant)
                        .with(csrfHeader(MERCHANT_CSRF, merchant)).header("X-Expected-Tenant", shopId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"审核通过首款商品","price":"29.90","stock":10,"published":true}
                                """))
                .andExpect(status().isCreated()).andReturn();
        String productId = value(createdProduct, "$.id");

        // C 端首页/店铺列表/全站搜索/单店目录立即可见
        mvc.perform(get("/api/shops")).andExpect(status().isOk()).andExpect(jsonPath("$[*].id", hasItem(shopId)));
        mvc.perform(get("/api/mall/shops").param("q", shopName)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(shopId));
        mvc.perform(get("/api/mall/products/search").param("q", "审核通过首款商品")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(productId));
        mvc.perform(get("/api/shops/{id}/products", shopId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.products[0].id").value(productId));

        // 7. 另一商家申请 -> 平台驳回（必填原因） -> 商家可见驳回原因且仍拦截 403 -> 改名重提回到 pending
        String seller2 = "seller2-" + suffix;
        String shop2 = "shop2-" + suffix;
        var guest2 = new MockHttpSession();
        mvc.perform(post("/api/merchant/register").session(guest2).with(csrfHeader(MERCHANT_CSRF, guest2))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","password":"123456"}
                                """.formatted(seller2)))
                .andExpect(status().isCreated());
        var merchant2 = merchantLogin(seller2, "123456");
        mvc.perform(post("/api/merchant/onboarding/shop").session(merchant2).with(csrfHeader(MERCHANT_CSRF, merchant2))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"shopId":"%s","shopName":"待驳回店铺"}
                                """.formatted(shop2)))
                .andExpect(status().isCreated());

        // 空原因驳回返 400
        mvc.perform(post("/api/platform/shops/{id}/reject", shop2).session(admin).with(csrfHeader(PLATFORM_CSRF, admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"  \"}"))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/api/platform/shops/{id}/reject", shop2).session(admin).with(csrfHeader(PLATFORM_CSRF, admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"名称含敏感词\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.approvalStatus").value("rejected"))
                .andExpect(jsonPath("$.reviewReason").value("名称含敏感词"))
                .andExpect(jsonPath("$.reviewedBy").value(ADMIN));
        assertThat(jdbc.queryForList("SELECT operation FROM platform_audit WHERE target = ? ORDER BY id", String.class, shop2))
                .contains("shop_rejected");

        // 被驳回商家仍可登录看到驳回原因，但业务接口 403、C 端不可见
        mvc.perform(get("/api/merchant/session").session(merchant2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.approvalStatus").value("rejected"))
                .andExpect(jsonPath("$.reviewReason").value("名称含敏感词"))
                .andExpect(jsonPath("$.shopReady").value(false));
        mvc.perform(get("/api/merchant/products").session(merchant2)).andExpect(status().isForbidden());
        mvc.perform(get("/api/shops/{id}/products", shop2)).andExpect(status().isNotFound());

        // 修改店铺名称重新提交，店铺编号保持不变，状态回到 pending 且清空驳回原因
        mvc.perform(put("/api/merchant/onboarding/shop").session(merchant2).with(csrfHeader(MERCHANT_CSRF, merchant2))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"shopName\":\"合规新店名\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shopId").value(shop2))
                .andExpect(jsonPath("$.shopName").value("合规新店名"))
                .andExpect(jsonPath("$.approvalStatus").value("pending"))
                .andExpect(jsonPath("$.reviewReason").value(nullValue()));

        mvc.perform(get("/api/platform/shops").param("approvalStatus", "pending").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem(shop2)));
    }

    @Test
    void pendingShopListUsesApprovalIndex() {
        var plan = jdbc.queryForList("""
                EXPLAIN SELECT s.id, s.name, s.enabled, s.approval_status, s.created_at
                FROM platform_shop s
                WHERE s.approval_status = 'pending'
                ORDER BY s.created_at DESC, s.id ASC
                """);
        assertThat(plan).isNotEmpty();
        assertThat(String.valueOf(plan.getFirst().get("key"))).isEqualTo("platform_shop_approval_idx");
    }

    @Test
    @org.springframework.transaction.annotation.Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void pendingMerchantPasswordChangeAndPlatformApprovalSucceedWithoutDeadlock() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String seller = "conc-" + suffix;
        String shopId = "cshop-" + suffix;
        try {
            var guest = new MockHttpSession();
            mvc.perform(post("/api/merchant/register").session(guest).with(csrfHeader(MERCHANT_CSRF, guest))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"%s\",\"password\":\"123456\"}".formatted(seller)))
                    .andExpect(status().isCreated());
            var merchant = merchantLogin(seller, "123456");
            mvc.perform(post("/api/merchant/onboarding/shop").session(merchant).with(csrfHeader(MERCHANT_CSRF, merchant))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"shopId\":\"%s\",\"shopName\":\"并发测试店\"}".formatted(shopId)))
                    .andExpect(status().isCreated());

            // pending 店铺商家改密（命中已绑店 SQL 分支且不因 enabled=FALSE 误踢 401）
            mvc.perform(post("/api/merchant/session/password").session(merchant).with(csrfHeader(MERCHANT_CSRF, merchant))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"currentPassword\":\"123456\",\"password\":\"concurrent-pass-88\"}"))
                    .andExpect(status().isNoContent());

            var admin = platformLogin(new MockHttpSession());
            mvc.perform(post("/api/platform/shops/{id}/approve", shopId).session(admin).with(csrfHeader(PLATFORM_CSRF, admin)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.approvalStatus").value("approved"));

            var relogged = merchantLogin(seller, "concurrent-pass-88");
            mvc.perform(get("/api/merchant/session").session(relogged))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.shopReady").value(true));
        } finally {
            jdbc.update("DELETE FROM platform_audit WHERE target = ?", shopId);
            jdbc.update("DELETE FROM platform_account WHERE username = ?", seller);
            jdbc.update("DELETE FROM platform_shop WHERE id = ?", shopId);
        }
    }

    private MockHttpSession merchantLogin(String username, String password) throws Exception {
        var session = new MockHttpSession();
        mvc.perform(post("/login").session(session).with(csrfHeader(MERCHANT_CSRF, session))
                        .param("username", username).param("password", password))
                .andExpect(redirectedUrl("/live.html"));
        return session;
    }

    private MockHttpSession platformLogin(MockHttpSession session) throws Exception {
        mvc.perform(post("/api/platform/login").session(session).with(csrfHeader(PLATFORM_CSRF, session))
                        .param("username", ADMIN).param("password", ADMIN_PASSWORD))
                .andExpect(status().isNoContent());
        return session;
    }

    private MockHttpSession registerAndLoginCustomer(String username) throws Exception {
        var session = new MockHttpSession();
        mvc.perform(post("/api/customer/register").session(session).with(csrfHeader(CUSTOMER_CSRF, session))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","nickname":"测试买家","password":"customer-password-1"}
                                """.formatted(username)))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/customer/login").session(session).with(csrfHeader(CUSTOMER_CSRF, session))
                        .param("username", username).param("password", "customer-password-1"))
                .andExpect(status().isNoContent());
        return session;
    }

    private RequestPostProcessor csrfHeader(String endpoint, MockHttpSession session) throws Exception {
        var result = mvc.perform(get(endpoint).session(session)).andExpect(status().isOk()).andReturn();
        String headerName = value(result, "$.csrfHeader");
        String token = value(result, "$.csrfToken");
        return request -> {
            request.addHeader(headerName, token);
            return request;
        };
    }

    private static String value(MvcResult result, String path) throws Exception {
        return JsonPath.read(result.getResponse().getContentAsString(StandardCharsets.UTF_8), path);
    }
}
