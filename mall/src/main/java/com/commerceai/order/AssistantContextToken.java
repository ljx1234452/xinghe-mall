package com.commerceai.order;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;

/**
 * 智能客服内部工具调用上下文令牌（{@code X-Mall-Context}）签发与验签器。
 *
 * <p>安全设计：
 * <ul>
 *   <li>由 {@link AssistantService} 在发起单轮对话时签发，将 {@code customerId}、{@code shopId}、{@code threadId}、{@code requestId}
 *       封装进令牌载荷并设置 60 秒短有效期，随请求下发给 Python Agent。</li>
 *   <li>Python Agent 回调 MCP 内部工具（{@link MallInternalToolsController}）时通过 {@code X-Mall-Context} 请求头原样回传，
 *       工具层仅信任验签解析出的 {@link Scope}，从而在不暴露用户 Cookie/Session 且不允许 LLM 自报身份参数的前提下严格锁定数据边界。</li>
 *   <li>使用带领域分隔前缀 {@code xinghe-mall-tools/v1:} 的 HMAC-SHA256 签名，并通过 {@link MessageDigest#isEqual} 常量时间比对防御时序侧信道攻击。</li>
 * </ul>
 */
@Component
class AssistantContextToken {
    private final String secret;
    private final JsonMapper json;

    AssistantContextToken(@Value("${xinghe.assistant.auth-secret}") String secret, JsonMapper json) {
        this.secret = secret;
        this.json = json;
    }

    /** 为单轮智能客服请求签发 60 秒有效的 Base64URL 编码 HMAC 上下文令牌（{@code payload.signature}）。 */
    String issue(String customer, String shop, String thread, String request) {
        if (secret.isBlank()) return null;
        var encoder = Base64.getUrlEncoder().withoutPadding();
        var scope = new Scope(customer, shop, thread, request, Instant.now().plusSeconds(60).getEpochSecond());
        String payload = encoder.encodeToString(json.writeValueAsBytes(scope));
        return payload + "." + encoder.encodeToString(sign(payload));
    }

    /** 校验 {@code X-Mall-Context} 令牌长度、格式、HMAC 签名与过期时间，任一不满足即抛出 401。 */
    Scope require(String token) {
        if (secret.isBlank() || token == null || token.length() > 2048) throw unauthorized();
        String[] parts = token.split("\\.", -1);
        if (parts.length != 2) throw unauthorized();
        try {
            var decoder = Base64.getUrlDecoder();
            if (!MessageDigest.isEqual(sign(parts[0]), decoder.decode(parts[1]))) throw unauthorized();
            var scope = json.readValue(decoder.decode(parts[0]), Scope.class);
            if (scope == null || scope.expiresAt() <= Instant.now().getEpochSecond()) throw unauthorized();
            return scope;
        } catch (tools.jackson.core.JacksonException | IllegalArgumentException malformed) {
            throw unauthorized();
        }
    }

    /** 计算带协议版本域前缀（{@code xinghe-mall-tools/v1:}）的 HMAC-SHA256 签名，避免同一密钥跨用途碰撞。 */
    private byte[] sign(String payload) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(("xinghe-mall-tools/v1:" + payload).getBytes(StandardCharsets.US_ASCII));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Unable to sign mall tools context", failure);
        }
    }

    static ResponseStatusException unauthorized() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "商城工具会话无效或已失效。");
    }

    /** 经 HMAC 验证的可信工具调用作用域（{@code shopId == null} 表示平台全局客服会话，非空表示单店客服会话）。 */
    record Scope(String customerId, String shopId, String threadId, String requestId, long expiresAt) {}
}
