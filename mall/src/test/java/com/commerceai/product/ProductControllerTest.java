package com.commerceai.product;

import com.commerceai.platform.PlatformService;
import com.commerceai.security.AccountCredentialsRepository;
import com.commerceai.security.SecurityConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.MethodArgumentNotValidException;

import java.math.BigDecimal;
import java.time.Instant;

import static com.commerceai.security.SecurityFixtures.merchant;
import static com.commerceai.security.SecurityFixtures.stubMerchant;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ProductController.class)
@Import(SecurityConfig.class)
class ProductControllerTest {
    private static final String PRODUCTS = "/api/merchant/products";
    private static final String DRAFT = """
            {"name":"测试鼠标垫","price":"39.90","stock":12,"published":false}
            """;

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private ProductService products;

    @MockitoBean
    private PlatformService platform;

    @MockitoBean
    private AccountCredentialsRepository accounts;

    @BeforeEach
    void stubMerchantAccess() {
        stubMerchant(accounts, "a");
        stubMerchant(accounts, "b");
    }

    @Test
    void rejectsDraftCreationWithoutLogin() throws Exception {
        mvc.perform(post(PRODUCTS).with(csrf().asHeader())
                        .contentType(MediaType.APPLICATION_JSON).content(DRAFT))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(products);
    }

    @Test
    @WithMockUser(roles = "USER")
    void rejectsDraftCreationWithoutMerchantRole() throws Exception {
        mvc.perform(post(PRODUCTS).with(csrf().asHeader())
                        .contentType(MediaType.APPLICATION_JSON).content(DRAFT))
                .andExpect(status().isForbidden());

        verifyNoInteractions(products);
    }

    @Test
    void rejectsDraftCreationWithoutCsrf() throws Exception {
        mvc.perform(post(PRODUCTS).with(merchant("a")).contentType(MediaType.APPLICATION_JSON).content(DRAFT))
                .andExpect(status().isForbidden());

        verifyNoInteractions(products);
    }

    @Test
    void rejectsNegativeStock() throws Exception {
        var result = mvc.perform(post(PRODUCTS).with(merchant("a")).with(csrf().asHeader())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"测试鼠标垫","price":"39.90","stock":-1,"published":false}
                                """))
                .andExpect(status().isBadRequest())
                .andReturn();

        var error = assertInstanceOf(MethodArgumentNotValidException.class, result.getResolvedException());
        assertNotNull(error.getFieldError("stock"));
        verifyNoInteractions(products);
    }

    @Test
    void rejectsTenantFieldInRequest() throws Exception {
        mvc.perform(post(PRODUCTS).with(merchant("b")).with(csrf().asHeader())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"测试鼠标垫","price":"39.90","stock":12,"published":false,"tenantId":"a"}
                                """))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(products);
    }

    @Test
    void createsDraftForSignedInMerchant() throws Exception {
        var request = new CreateProductRequest("测试鼠标垫", new BigDecimal("39.90"), 12, false, null, null);
        var saved = new Product("a515fc81-35cc-42a8-b970-835f309376a3", "测试鼠标垫", 3990, 12, false,
                "", "", Instant.EPOCH, 1L);
        when(products.create("b", request)).thenReturn(saved);

        mvc.perform(post(PRODUCTS).with(merchant("b")).with(csrf().asHeader())
                        .contentType(MediaType.APPLICATION_JSON).content(DRAFT))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(saved.id()))
                .andExpect(jsonPath("$.productNo").value(1))
                .andExpect(jsonPath("$.priceCents").value(3990))
                .andExpect(jsonPath("$.published").value(false));

        verify(products).create("b", request);
    }
}
