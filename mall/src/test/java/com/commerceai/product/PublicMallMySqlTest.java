package com.commerceai.product;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIfEnvironmentVariable(named = "XINGHE_TEST_DB_PASSWORD", matches = ".+")
@ActiveProfiles("demo")
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:${XINGHE_TEST_DB_PORT:3307}/xinghe_mall_test"
                + "?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true",
        "spring.datasource.username=xinghe_test",
        "spring.datasource.password=${XINGHE_TEST_DB_PASSWORD}"
})
@AutoConfigureMockMvc
@Transactional
class PublicMallMySqlTest {
    private static final String PNG = "data:image/png;base64,"
            + "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGPQCN8NAAHlATsYVVpQAAAAAElFTkSuQmCC";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ProductService products;

    @Test
    void filtersDisabledShopsDraftsVariantPricesNumericNamesAndServesPublicCover() throws Exception {
        String fixture = "Mall" + UUID.randomUUID().toString().substring(0, 8);
        String disabledShop = "off-" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.update("INSERT INTO platform_shop (id, name, enabled) VALUES (?, ?, FALSE)", disabledShop, fixture + " 停业店");

        Product published = products.create("a", new CreateProductRequest(
                fixture + " Desk 2025", new BigDecimal("29.90"), 5, true, PNG, "desc",
                List.of(
                        new CreateProductRequest.VariantRequest(null, "标准款", new BigDecimal("20.00"), 3, PNG),
                        new CreateProductRequest.VariantRequest(null, "加宽款", new BigDecimal("60.00"), 2, ""))));
        Product draft = products.create("a", new CreateProductRequest(
                fixture + " Draft 2025", new BigDecimal("35.00"), 4, false, PNG, ""));
        Product hiddenByShop = products.create(disabledShop, new CreateProductRequest(
                fixture + " Closed 2025", new BigDecimal("35.00"), 4, true, PNG, ""));

        mvc.perform(get("/api/mall/products/search")
                        .param("q", fixture.toLowerCase(Locale.ROOT) + " desk 2025")
                        .param("minPriceCents", "5000")
                        .param("maxPriceCents", "7000")
                        .param("inStock", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[*].id", contains(published.id())))
                .andExpect(jsonPath("$.items[0].productNo").doesNotExist());

        // Numeric query must not match internal product_no when name does not contain it.
        mvc.perform(get("/api/mall/products/search")
                        .param("shopId", "a")
                        .param("q", Long.toString(published.productNo())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", not(hasItem(published.id()))));

        mvc.perform(get("/api/mall/products/search").param("shopId", disabledShop))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.items").isEmpty());

        mvc.perform(get("/api/shops/a/products/{id}/cover", draft.id())).andExpect(status().isNotFound());
        mvc.perform(get("/api/shops/{shop}/products/{id}/cover", disabledShop, hiddenByShop.id())).andExpect(status().isNotFound());

        var ok = mvc.perform(get("/api/shops/a/products/{id}/cover", published.id()))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_PNG))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "public, max-age=60, must-revalidate"))
                .andExpect(header().exists(HttpHeaders.ETAG))
                .andReturn();
        String etag = ok.getResponse().getHeader(HttpHeaders.ETAG);
        assertThat(etag).isNotBlank();
        mvc.perform(get("/api/shops/a/products/{id}/cover", published.id()).header(HttpHeaders.IF_NONE_MATCH, etag))
                .andExpect(status().isNotModified())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "public, max-age=60, must-revalidate"));
    }

    @Test
    void v3IndexesSupportDescendingPublicOrderWithoutFilesort() {
        List<Map<String, Object>> shopPlan = jdbc.queryForList("""
                EXPLAIN SELECT id, name FROM platform_shop
                WHERE enabled = TRUE
                ORDER BY created_at DESC, id ASC
                LIMIT 12
                """);
        assertThat(shopPlan).isNotEmpty();
        assertThat(String.valueOf(shopPlan.getFirst().get("Extra"))).doesNotContain("Using filesort");
    }
}
