package com.commerceai.product;

import com.commerceai.platform.PlatformService;
import com.commerceai.security.AccountCredentialsRepository;
import com.commerceai.security.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest({PublicMallController.class, ProductController.class})
@Import(SecurityConfig.class)
class PublicMallControllerTest {
    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private PublicMallService publicMall;

    @MockitoBean
    private ProductService products;

    @MockitoBean
    private PlatformService platform;

    @MockitoBean
    private AccountCredentialsRepository accounts;

    @Test
    void anonymousReadEndpointsSucceedWithoutCreatingSessionsOrExposingProductNo() throws Exception {
        Instant updated = Instant.parse("2026-12-31T01:00:00Z");
        var shopCard = new PublicMallService.PublicShopCard("a", "星河文具", 4, 3,
                List.of("/api/shops/a/products/p1/cover?v=1"));
        var summary = new PublicMallService.PublicProductSummary("p1", "a", "星河文具", "云感鼠标垫",
                3990, 5990, 12, "/api/shops/a/products/p1/cover?v=1", updated);

        when(publicMall.home(6, 12)).thenReturn(new PublicMallService.MallHome(
                new PublicMallService.Stats(2, 10), List.of(shopCard), List.of(summary)));
        when(publicMall.shops("", false, "default", 1, 12)).thenReturn(new PublicMallService.ShopPage(
                List.of(shopCard), 1, 1, 12, 1));
        when(publicMall.searchProducts("鼠标垫", null, false, null, null, "updatedDesc", 1, 20)).thenReturn(
                new PublicMallService.ProductSearchPage(List.of(summary), 1, 1, 20, 1));
        when(platform.publicShops()).thenReturn(List.of(new PlatformService.PublicShop("a", "星河文具")));

        var homeResult = mvc.perform(get("/api/mall/home"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andExpect(jsonPath("$.stats.shopCount").value(2))
                .andExpect(jsonPath("$.latestProducts[0].productNo").doesNotExist())
                .andReturn();
        assertNull(homeResult.getRequest().getSession(false));

        var shopsResult = mvc.perform(get("/api/mall/shops"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andExpect(jsonPath("$.items[0].id").value("a"))
                .andReturn();
        assertNull(shopsResult.getRequest().getSession(false));

        var searchResult = mvc.perform(get("/api/mall/products/search").param("q", "鼠标垫"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andExpect(jsonPath("$.items[0].name").value("云感鼠标垫"))
                .andExpect(jsonPath("$.items[0].productNo").doesNotExist())
                .andReturn();
        assertNull(searchResult.getRequest().getSession(false));

        mvc.perform(head("/api/mall/home")).andExpect(status().isOk());
        mvc.perform(get("/api/shops"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value("a"));
    }

    @Test
    void publicCoverSetsCacheControlEtagAndReturns304OnIfNoneMatch() throws Exception {
        byte[] png = new byte[] {(byte) 0x89, 0x50, 0x4e, 0x47};
        String etag = "\"0123456789abcdef0123456789abcdef\"";
        when(publicMall.publicCover("a", "p1", null)).thenReturn(new PublicMallService.CoverResult(etag, png, false));
        when(publicMall.publicCover("a", "p1", etag)).thenReturn(new PublicMallService.CoverResult(etag, null, true));
        when(publicMall.publicCover("closed", "p1", null)).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND));

        var ok = mvc.perform(get("/api/shops/a/products/p1/cover"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_PNG))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "public, max-age=60, must-revalidate"))
                .andExpect(header().string(HttpHeaders.ETAG, etag))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andExpect(content().bytes(png))
                .andReturn();
        assertNull(ok.getRequest().getSession(false));

        var notModified = mvc.perform(get("/api/shops/a/products/p1/cover").header(HttpHeaders.IF_NONE_MATCH, etag))
                .andExpect(status().isNotModified())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "public, max-age=60, must-revalidate"))
                .andExpect(header().string(HttpHeaders.ETAG, etag))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andReturn();
        assertNull(notModified.getRequest().getSession(false));

        mvc.perform(head("/api/shops/a/products/p1/cover")).andExpect(status().isOk());
        mvc.perform(get("/api/shops/closed/products/p1/cover")).andExpect(status().isNotFound());
    }

    @Test
    void nonReadMethodsOnPublicMallAndShopPathsReturnForbidden() throws Exception {
        mvc.perform(post("/api/mall/home").with(csrf())).andExpect(status().isForbidden());
        mvc.perform(put("/api/mall/shops").with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete("/api/mall/products/search").with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/api/shops/a/products").with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete("/api/shops/a/products/p1/cover").with(csrf())).andExpect(status().isForbidden());
    }
}
