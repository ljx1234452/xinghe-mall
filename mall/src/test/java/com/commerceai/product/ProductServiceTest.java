package com.commerceai.product;

import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProductServiceTest {
    private final ProductMapper mapper = mock(ProductMapper.class);
    private final ProductService products = new ProductService(mapper, mock(ApplicationEventPublisher.class));

    @Test
    void createsDraftWithExactPriceAndTenant() {
        when(mapper.allocatedProductNumber("a")).thenReturn(21L);

        Product saved = products.create("a", draft());

        assertEquals(saved.id(), UUID.fromString(saved.id()).toString());
        assertEquals(21L, saved.productNo());
        assertEquals("测试鼠标垫", saved.name());
        assertEquals(3990, saved.priceCents());
        assertEquals(12, saved.stock());
        assertFalse(saved.published());
        verify(mapper).advanceProductNumber("a");
        verify(mapper).insert("a", saved);
    }

    @Test
    void editReturnsNotFoundWhenNoProductMatchesTenantAndId() {
        String id = UUID.randomUUID().toString();

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class, () -> products.update("b", id, draft()));

        assertEquals(HttpStatus.NOT_FOUND, error.getStatusCode());
        verify(mapper).lockWriteState("b", id);
        verify(mapper, never()).update(eq("b"), any(Product.class));
    }

    @Test
    void publicationReturnsNotFoundWhenNoProductMatchesTenantAndId() {
        String id = UUID.randomUUID().toString();
        when(mapper.updatePublished("b", id, true)).thenReturn(0);

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class, () -> products.setPublished("b", id, true));

        assertEquals(HttpStatus.NOT_FOUND, error.getStatusCode());
        verify(mapper).updatePublished("b", id, true);
    }

    private static CreateProductRequest draft() {
        return new CreateProductRequest("测试鼠标垫", new BigDecimal("39.90"), 12, false, "", "");
    }
}
