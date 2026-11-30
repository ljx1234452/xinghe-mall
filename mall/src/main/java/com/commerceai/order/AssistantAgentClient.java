package com.commerceai.order;

import com.commerceai.TraceIdFilter;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Java 商城后端调用 Python 智能客服 Agent 服务的内部 HTTP/SSE 客户端。
 *
 * <p>跨服务通信契约：
 * <ul>
 *   <li>鉴权机制：使用共享密钥 {@code xinghe.assistant.auth-secret} 作为 {@code Bearer} 令牌访问 Python 端内部接口。</li>
 *   <li>接口列表：{@code POST /internal/mall/chat}（同步对话）、{@code POST /internal/mall/chat/stream}（SSE 流式对话）、
 *       {@code PUT /internal/mall/policy-index}（构建店铺政策向量/知识索引）。</li>
 *   <li>工具回调闭环：请求体 {@link Chat#contextToken()} 携带 {@link AssistantContextToken} 签发的短期 HMAC 上下文令牌，
 *       供 Python Agent 通过 MCP 工具反向调用 {@link MallInternalToolsController} 查询订单或预创建操作确认卡片。</li>
 * </ul>
 */
@Component
class AssistantAgentClient {
    private static final Logger LOG = LoggerFactory.getLogger(AssistantAgentClient.class);
    private final RestClient client;
    private final HttpClient http;
    private final JsonMapper json;
    private final String baseUrl;
    private final String secret;

    AssistantAgentClient(@Value("${xinghe.assistant.base-url}") String baseUrl,
                         @Value("${xinghe.assistant.auth-secret}") String secret,
                         JsonMapper json) {
        // 强制使用 HTTP/1.1 并限制连接超时 3s、同步读超时 25s，避免长连接协议协商阻塞或慢请求拖垮线程
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build();
        var factory = new JdkClientHttpRequestFactory(this.http);
        factory.setReadTimeout(Duration.ofSeconds(25));
        this.client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
        this.json = json;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.secret = secret;
    }

    /** 同步调用 Python Agent 完成单轮商城客服问答（用于非流式聊天及商家后台政策草稿试聊）。 */
    Reply chat(Chat request) {
        if (secret.isBlank()) throw new IllegalStateException("Mall assistant service credentials are missing");
        String traceId = MDC.get(TraceIdFilter.MDC_KEY);
        String path = "/internal/mall/chat";
        LOG.info("Calling Agent POST {}", path);
        return Objects.requireNonNull(client.post().uri(path).headers(headers -> {
                    headers.setBearerAuth(secret);
                    if (traceId != null) headers.set(TraceIdFilter.HEADER_NAME, traceId);
                }).contentType(MediaType.APPLICATION_JSON).body(request).retrieve().body(Reply.class));
    }

    /** 推送商家政策草稿内容至 Python Agent 构建指定 {@code shopId + versionId} 的知识索引。 */
    void buildPolicy(ShopAssistantPolicies.Build build) {
        if (secret.isBlank()) throw new IllegalStateException("Mall assistant service credentials are missing");
        client.put().uri("/internal/mall/policy-index").headers(headers -> headers.setBearerAuth(secret))
                .contentType(MediaType.APPLICATION_JSON).body(build).retrieve().toBodilessEntity();
    }

    /**
     * 消费 Python Agent 的 SSE 流（超时 35s，覆盖后台 40s 过期阈值窗口）：
     * 逐行解析 {@code data:} JSON 事件，实时透传 {@code status}（工具执行阶段提示）与 {@code token}（增量文本），
     * 直至收到携带完整结构化 {@link Reply} 的 {@code done} 事件返回；遇到 {@code error} 或流提前断开则抛异常交由上层降级转人工提示。
     */
    Reply streamChat(Chat request, Consumer<String> onToken, Consumer<String> onStatus) {
        if (secret.isBlank()) throw new IllegalStateException("Mall assistant service credentials are missing");
        String traceId = MDC.get(TraceIdFilter.MDC_KEY);
        String path = "/internal/mall/chat/stream";
        LOG.info("Calling Agent POST {}", path);
        var httpRequest = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(35))
                .header("Authorization", "Bearer " + secret)
                .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .header("Accept", MediaType.TEXT_EVENT_STREAM_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(request), StandardCharsets.UTF_8));
        if (traceId != null) httpRequest.header(TraceIdFilter.HEADER_NAME, traceId);
        try {
            HttpResponse<java.util.stream.Stream<String>> response = http.send(httpRequest.build(), HttpResponse.BodyHandlers.ofLines());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Mall assistant stream returned HTTP " + response.statusCode());
            }
            try (var lines = response.body()) {
                var iterator = lines.iterator();
                while (iterator.hasNext()) {
                    String line = iterator.next();
                    if (!line.startsWith("data:")) continue;
                    String payload = line.substring(5).trim();
                    if (payload.isEmpty()) continue;
                    StreamEvent event = json.readValue(payload, StreamEvent.class);
                    if ("status".equals(event.type()) && event.status() != null && !event.status().isBlank()) {
                        onStatus.accept(event.status());
                    } else if ("token".equals(event.type()) && event.content() != null && !event.content().isEmpty()) {
                        onToken.accept(event.content());
                    } else if ("done".equals(event.type()) && event.reply() != null) {
                        return event.reply();
                    } else if ("error".equals(event.type())) {
                        throw new IllegalStateException(event.detail() == null ? "Mall assistant stream failed" : event.detail());
                    }
                }
            }
            throw new IllegalStateException("Mall assistant stream closed before completion");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Mall assistant stream interrupted", interrupted);
        } catch (IOException failure) {
            throw new IllegalStateException("Mall assistant stream IO error", failure);
        }
    }

    private record StreamEvent(String type, String content, String status, String detail, Reply reply) {}

    /** 发送给 Python Agent 的单轮上下文快照（含订单摘要、店铺范围、政策版本作用域、商品上下文及工具回调令牌）。 */
    record Chat(String threadId, String requestId, String message, String focusedOrderNumber, String selectedOrderNumber,
                String previousOrderNumber, List<Shop> enabledShops, List<Order> orders, boolean ordersTruncated,
                List<HistoryTurn> history, @JsonInclude(JsonInclude.Include.NON_NULL) String shopId,
                @JsonInclude(JsonInclude.Include.NON_NULL) PolicyScope policyScope,
                @JsonInclude(JsonInclude.Include.NON_NULL) ProductContext product,
                @JsonInclude(JsonInclude.Include.NON_NULL) String contextToken) {
        Chat(String threadId, String requestId, String message, String focusedOrderNumber, String selectedOrderNumber,
             String previousOrderNumber, List<Shop> enabledShops, List<Order> orders, boolean ordersTruncated,
             List<HistoryTurn> history, String shopId, PolicyScope policyScope) {
            this(threadId, requestId, message, focusedOrderNumber, selectedOrderNumber, previousOrderNumber,
                    enabledShops, orders, ordersTruncated, history, shopId, policyScope, null, null);
        }

        @Override public String toString() { return "Chat[threadId=" + threadId + ", requestId=" + requestId + "]"; }
    }
    record ProductContext(String id, String shopId, String name, String description, List<String> variants) {}
    record HistoryTurn(String user, String assistant) {}
    record Shop(String shopId, String shopName) {}
    record Item(String name, String variant, int quantity) {}
    record Order(String number, String shopId, String shopName, String status, List<String> itemNames, List<Item> items, long createdAt, String carrier,
                 String tracking, Long shippedAt, boolean cancellationPending, List<String> eligibleItems, List<String> activeAfterSales,
                 @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> refundedItems) {
        Order(String number, String shopId, String shopName, String status, List<String> itemNames, List<Item> items, long createdAt,
              String carrier, String tracking, Long shippedAt, boolean cancellationPending, List<String> eligibleItems,
              List<String> activeAfterSales) {
            this(number, shopId, shopName, status, itemNames, items, createdAt, carrier, tracking, shippedAt, cancellationPending,
                    eligibleItems, activeAfterSales, List.of());
        }
    }
    record OrderChoice(String shopId, String shopName, String orderNumber, String label) {}
    record ActionLink(String kind, String orderNumber) {}
    record PolicyScope(String shopId, String versionId) {}
    record Citation(String title, String source, String shopId, String versionId) {}
    record Handoff(String shopId, String orderNumber) {}
    /** Python Agent 返回的结构化回复载荷，Java 层落库前会对其中引用的订单、店铺、知识引用及草稿卡片再次做归属校验。 */
    record Reply(String reply, List<OrderChoice> orderChoices, List<Shop> shopChoices, List<ActionLink> actionLinks,
                 List<Citation> citations, String selectedOrderNumber, Handoff handoff, boolean suggestHuman,
                 boolean policyUnavailable, AssistantActionDrafts.Card actionDraft) {
        Reply(String reply, List<OrderChoice> orderChoices, List<Shop> shopChoices, List<ActionLink> actionLinks,
              List<Citation> citations, String selectedOrderNumber, Handoff handoff, boolean suggestHuman,
              boolean policyUnavailable) {
            this(reply, orderChoices, shopChoices, actionLinks, citations, selectedOrderNumber, handoff,
                    suggestHuman, policyUnavailable, null);
        }
        Reply(String reply, List<OrderChoice> orderChoices, List<Shop> shopChoices, List<ActionLink> actionLinks,
              List<Citation> citations, String selectedOrderNumber, Handoff handoff, boolean suggestHuman) {
            this(reply, orderChoices, shopChoices, actionLinks, citations, selectedOrderNumber, handoff, suggestHuman, false);
        }
    }

    /** 过滤知识引用：仅保留平台通用规则（{@code shopId == null}）或与当前请求 {@code PolicyScope}（店铺 + 版本号）严格一致的条目，防止跨店/跨版本引用串台。 */
    static List<Citation> scopedCitations(List<Citation> citations, PolicyScope scope) {
        return citations.stream().filter(citation -> citation.shopId() == null || (scope != null
                && scope.shopId().equals(citation.shopId()) && scope.versionId().equals(citation.versionId()))).toList();
    }
}
