package com.commerceai.product;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;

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
