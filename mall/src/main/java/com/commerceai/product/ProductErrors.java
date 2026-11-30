package com.commerceai.product;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;

/**
 * 商品模块参数与封面图片校验异常转换器。
 * 将 Bean Validation 字段错误及 {@link ProductCover.InvalidCoverException} 统一封装为带 {@code fieldErrors} 映射的 400 {@link ProblemDetail}。
 */
@RestControllerAdvice
public class ProductErrors {
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail invalidForm(MethodArgumentNotValidException error) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (var field : error.getBindingResult().getFieldErrors()) {
            fields.putIfAbsent(field.getField(), field.getDefaultMessage() == null ? "字段格式无效" : field.getDefaultMessage());
        }
        return invalidFields(fields);
    }

    @ExceptionHandler(ProductCover.InvalidCoverException.class)
    ProblemDetail invalidCover(ProductCover.InvalidCoverException error) {
        return invalidFields(Map.of("imageUrl", error.getReason()));
    }

    private ProblemDetail invalidFields(Map<String, String> fields) {
        String message = String.join("，", new LinkedHashSet<>(fields.values()));
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, message);
        problem.setProperty("fieldErrors", fields);
        return problem;
    }
}
