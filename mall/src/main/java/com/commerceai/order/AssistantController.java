package com.commerceai.order;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.security.Principal;
import java.util.List;

/**
 * 顾客端智能客服 HTTP/SSE 接口控制器（{@code /api/customer/assistant}）。
 *
 * <p>负责暴露多会话管理（平台全局客服与单店客服）、历史分页拉取、同步与 SSE 流式问答、
 * 一键转接店铺人工客服（{@code /handoff}）、操作确认卡片确认/取消（{@code /actions/{draftId}/confirm|cancel}）及上下文重置接口。
 */
@RestController
@RequestMapping("/api/customer/assistant")
class AssistantController {
    private final AssistantService assistant;

    AssistantController(AssistantService assistant) { this.assistant = assistant; }

    /** 按游标（{@code before}/{@code after}）或指定轮次 {@code requestId} 查询智能客服消息历史。 */
    @GetMapping("/messages")
    ResponseEntity<AssistantService.Page> messages(Principal principal, @RequestParam(required = false) Long before,
            @RequestParam(required = false) Long after, @RequestParam(required = false) String requestId,
            @RequestParam(required = false) String threadId) {
        return noStore(assistant.history(principal.getName(), threadId, before, after, requestId));
    }

    /** 查询指定店铺的营业状态及智能客服启用状态（用于前端决定展示智能客服入口或直接引导人工客服）。 */
    @GetMapping("/shop")
    ResponseEntity<AssistantService.ShopStatus> shop(@RequestParam String shopId) {
        return noStore(assistant.shopStatus(shopId));
    }

    /** 列出当前顾客在全局或指定 {@code shopId} 范围下的智能客服历史会话列表。 */
    @GetMapping("/threads")
    ResponseEntity<List<AssistantService.ThreadSummary>> threads(Principal principal, @RequestParam(required = false) String shopId) {
        return noStore(assistant.conversations(principal.getName(), shopId));
    }

    /** 幂等创建或获取绑定到全局或特定 {@code shopId} 的智能客服会话。 */
    @PutMapping("/threads/{id}")
    ResponseEntity<AssistantService.ThreadView> create(Principal principal, @PathVariable String id,
            @RequestParam(required = false) String shopId) {
        return noStore(assistant.create(principal.getName(), id, shopId));
    }

    /** 软删除指定的智能客服会话（若有在途处理中的消息则拒绝删除）。 */
    @DeleteMapping("/threads/{id}")
    ResponseEntity<Void> delete(Principal principal, @PathVariable String id) {
        assistant.delete(principal.getName(), id);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    /** 同步发送顾客提问并等待智能客服完整回复。 */
    @PostMapping("/send")
    ResponseEntity<AssistantService.Sent> send(Principal principal, @RequestBody AssistantService.Send input) {
        return noStore(assistant.send(principal.getName(), input));
    }

    /** SSE 流式发送顾客提问，设置 {@code X-Accel-Buffering: no} 禁止反向代理缓冲，实时推送状态与增量 token。 */
    @PostMapping(value = "/send/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    ResponseEntity<SseEmitter> sendStream(Principal principal, @RequestBody AssistantService.Send input) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.TEXT_EVENT_STREAM).header("X-Accel-Buffering", "no")
                .body(assistant.sendStream(principal.getName(), input));
    }

    /** 顾客主动发起转人工客服，将当前咨询上下文桥接至目标店铺的 {@link SupportService} 会话。 */
    @PostMapping("/handoff")
    ResponseEntity<AssistantService.Transferred> handoff(Principal principal, @RequestBody AssistantService.Transfer input) {
        return noStore(assistant.transfer(principal.getName(), input));
    }

    /** 顾客确认智能客服生成的取消订单或售后申请确认卡片，触发真实业务提交。 */
    @PostMapping("/actions/{draftId}/confirm")
    ResponseEntity<AssistantActionDrafts.Card> confirm(Principal principal, @PathVariable String draftId) {
        return noStore(assistant.resolveAction(principal.getName(), draftId, true));
    }

    /** 顾客取消智能客服生成的确认卡片。 */
    @PostMapping("/actions/{draftId}/cancel")
    ResponseEntity<AssistantActionDrafts.Card> cancel(Principal principal, @PathVariable String draftId) {
        return noStore(assistant.resolveAction(principal.getName(), draftId, false));
    }

    /** 重置智能客服对话上下文（保留历史消息展示，但切换底层 {@code agent_thread_id} 并推进 {@code context_after} 游标）。 */
    @PostMapping("/reset")
    ResponseEntity<AssistantService.ThreadView> reset(Principal principal, @RequestParam(required = false) String threadId) {
        return noStore(assistant.reset(principal.getName(), threadId));
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
