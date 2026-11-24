package com.commerceai.product;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;

import static com.commerceai.security.SecurityFixtures.merchant;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIfEnvironmentVariable(named = "XINGHE_TEST_DB_PASSWORD", matches = ".+")
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:${XINGHE_TEST_DB_PORT:3307}/xinghe_mall_test"
                + "?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true",
        "spring.datasource.username=xinghe_test",
        "spring.datasource.password=${XINGHE_TEST_DB_PASSWORD}"
})
@AutoConfigureMockMvc
@Transactional
class ProductMySqlTest {
    private static final String PRODUCTS = "/api/merchant/products";
    private static final String SHOP_PRODUCT = "/api/shops/a/products/{id}";
    private static final String DRAFT = """
            {"name":"测试鼠标垫","price":"39.90","stock":12,"published":false}
            """;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void draftIsWrittenToMySqlAndHiddenFromConsumers() throws Exception {
        String id = saveDraft();

        var row = jdbc.queryForMap("""
                SELECT tenant_id, name, price_cents, stock, published
                FROM product WHERE id = ?
                """, id);
        assertThat(row)
                .containsEntry("tenant_id", "a")
                .containsEntry("name", "测试鼠标垫")
                .containsEntry("price_cents", 3990)
                .containsEntry("stock", 12)
                .containsEntry("published", false);

        mvc.perform(get(SHOP_PRODUCT, id)).andExpect(status().isNotFound());
    }

    @Test
    void onlyTheOwningMerchantCanEditOrPublish() throws Exception {
        String id = saveDraft();

        mvc.perform(put(PRODUCTS + "/{id}", id)
                        .with(merchant("b"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"测试鼠标垫","price":"39.90","stock":0,"published":false}
                                """))
                .andExpect(status().isNotFound());
        mvc.perform(put(PRODUCTS + "/{id}/publication", id)
                        .with(merchant("b"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"published\":true}"))
                .andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT published FROM product WHERE id = ?", Boolean.class, id))
                .isFalse();

        mvc.perform(put(PRODUCTS + "/{id}/publication", id)
                        .with(merchant("a"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"published\":true}"))
                .andExpect(status().isNoContent());
        mvc.perform(get(SHOP_PRODUCT, id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.stock").value(12));
    }

    private String saveDraft() throws Exception {
        var response = mvc.perform(post(PRODUCTS)
                        .with(merchant("a"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(DRAFT))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.priceCents").value(3990))
                .andExpect(jsonPath("$.published").value(false))
                .andReturn().getResponse();
        return JsonPath.read(response.getContentAsString(StandardCharsets.UTF_8), "$.id");
    }
}
