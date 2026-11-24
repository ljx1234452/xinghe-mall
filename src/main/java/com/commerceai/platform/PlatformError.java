package com.commerceai.platform;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

import java.util.Map;

final class PlatformError extends RuntimeException {
    private final HttpStatus status;
    private final String field;

    private PlatformError(HttpStatus status, String field, String message) {
        super(message);
        this.status = status;
        this.field = field;
    }

    static PlatformError field(String field, String message) {
        return new PlatformError(HttpStatus.BAD_REQUEST, field, message);
    }

    static PlatformError conflict(String field, String message) {
        return new PlatformError(HttpStatus.CONFLICT, field, message);
    }

    static PlatformError notFound(String message) {
        return new PlatformError(HttpStatus.NOT_FOUND, null, message);
    }

    ProblemDetail problem() {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, getMessage());
        if (field != null) body.setProperty("fieldErrors", Map.of(field, getMessage()));
        return body;
    }
}
