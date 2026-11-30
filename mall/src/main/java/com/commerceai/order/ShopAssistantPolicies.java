package com.commerceai.order;

import com.commerceai.platform.PlatformService;
import com.commerceai.security.MerchantIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * 店铺智能客服政策草稿、后台异步知识索引构建与版本发布状态机服务。
 *
 * <p>版本演进与跨服务同步机制：
 * <ul>
 *   <li>草稿不可变演进：每次修改发货、快递、包邮、售后政策或 FAQ 均生成新的版本 UUID 作为 {@code draft_id}，同时校验 {@code expectedDraftId} 拦截多人覆盖写。</li>
 *   <li>异步租约构建（{@link #buildNext}）：定时任务扫描当前被 {@code draft_id} 指向且 {@code build_status = 'pending'} 的草稿，
 *       先通过乐观更新将 {@code build_after} 推迟 90 秒作为多实例互斥租约，再调用 {@link AssistantAgentClient#buildPolicy} 通知 Python Agent 构建知识索引。</li>
 *   <li>政策发布门禁：草稿索引就绪且经过商家试聊后才能成为线上政策版本。客服开关可独立启停，未发布政策时使用平台默认客服。</li>
 * </ul>
 */
@Service
class ShopAssistantPolicies {
    private static final Logger LOG = LoggerFactory.getLogger(ShopAssistantPolicies.class);
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final AssistantAgentClient agent;
    private final PlatformService platform;

    ShopAssistantPolicies(JdbcTemplate jdbc, JsonMapper json, AssistantAgentClient agent, PlatformService platform) {
        this.jdbc = jdbc;
        this.json = json;
        this.agent = agent;
        this.platform = platform;
    }

    State state(String shop) {
        return jdbc.query("""
                SELECT s.enabled, s.active_id, p.id, p.content, p.build_status, p.previewed
                FROM shop_assistant_settings s
                LEFT JOIN shop_assistant_policy p ON p.id = s.draft_id AND p.shop_id = s.shop_id
                WHERE s.shop_id = ?
                """, (row, index) -> new State(row.getBoolean(1), row.getString(2),
                row.getString(3) == null ? null : new Draft(row.getString(3),
                        json.readValue(row.getString(4), Content.class), row.getString(5), row.getBoolean(6))),
                shop).stream().findFirst().orElse(new State(true, null, null));
    }

    /** 查询指定店铺当前对外生效的政策版本作用域（未开启或未发布返回 {@code null}）。 */
    AssistantAgentClient.PolicyScope active(String shop) {
        if (shop == null) return null;
        return live(shop).scope(shop);
    }

    AssistantAgentClient.PolicyScope requireEnabled(String shop) {
        var settings = live(shop);
        if (!settings.enabled()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该店智能客服当前未开启，可联系店铺人工客服。");
        }
        return settings.scope(shop);
    }

    private Live live(String shop) {
        return jdbc.query("SELECT enabled, active_id FROM shop_assistant_settings WHERE shop_id = ?",
                (row, index) -> new Live(row.getBoolean(1), row.getString(2)), shop)
                .stream().findFirst().orElse(new Live(true, null));
    }

    /** 保存政策草稿：锁定店铺配置行并核对 {@code expectedDraftId}；内容无实质变化则幂等跳过，否则新建 {@code pending} 草稿版本等待索引构建。 */
    @Transactional
    public State save(String shop, Save input) {
        lock(shop);
        State before = state(shop);
        String expected = input.expectedDraftId();
        if (!Objects.equals(expected, before.draft() == null ? null : before.draft().id())) throw stale();
        Content content = normalize(input.content());
        if (before.draft() != null && content.equals(before.draft().content())) return before;
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO shop_assistant_policy (id, shop_id, content) VALUES (?, ?, ?)",
                id, shop, json.writeValueAsString(content));
        jdbc.update("UPDATE shop_assistant_settings SET draft_id = ? WHERE shop_id = ?", id, shop);
        return state(shop);
    }

    @Transactional
    public State retry(String shop, String id) {
        lock(shop);
        Draft draft = draft(shop, id);
        if (draft.buildStatus().equals("failed")) {
            jdbc.update("""
                    UPDATE shop_assistant_policy SET build_status = 'pending', build_after = CURRENT_TIMESTAMP(6)
                    WHERE id = ? AND shop_id = ?
                    """, draft.id(), shop);
        }
        return state(shop);
    }

    /**
     * 商家端草稿试聊：构造与真实顾客解耦的虚拟示例订单及指定草稿版本 {@code PolicyScope} 调用 Python Agent，
     * 不签发 {@code contextToken}（禁止试聊期间调用真实订单工具），成功后原子标记草稿 {@code previewed = TRUE}。
     */
    Preview preview(String shop, String id, String message) {
        Draft draft = draft(shop, id);
        if (!draft.buildStatus().equals("ready")) throw notReady();
        String question = text(message, 500);
        if (question.isBlank()) throw bad("请输入试聊问题。");
        var store = platform.requirePublicShop(shop);
        String request = UUID.randomUUID().toString();
        var demoOrder = new AssistantAgentClient.Order(UUID.randomUUID().toString(), shop, store.name(), "pending",
                List.of("示例商品"), List.of(new AssistantAgentClient.Item("示例商品", null, 1)),
                System.currentTimeMillis(), null, null, null, false, List.of(), List.of());
        var scope = new AssistantAgentClient.PolicyScope(shop, draft.id());
        AssistantAgentClient.Reply reply;
        try {
            reply = agent.chat(new AssistantAgentClient.Chat(request, request, question, null, null, null,
                    List.of(new AssistantAgentClient.Shop(shop, store.name())), List.of(demoOrder),
                    false, List.of(), shop, scope));
        } catch (RuntimeException failure) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "试聊暂不可用，请重试。", failure);
        }
        if (reply.policyUnavailable() || reply.reply() == null || reply.reply().isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "草稿知识暂不可用，请重试。");
        }
        int updated = jdbc.update("""
                UPDATE shop_assistant_policy p JOIN shop_assistant_settings s ON s.shop_id = p.shop_id AND s.draft_id = p.id
                SET p.previewed = TRUE WHERE p.id = ? AND p.shop_id = ? AND p.build_status = 'ready'
                """, draft.id(), shop);
        if (updated == 0 && !draft(shop, id).previewed()) throw stale();
        return new Preview(draft.id(), reply.reply(), AssistantAgentClient.scopedCitations(reply.citations(), scope));
    }

    /** 正式发布草稿：要求索引状态为 {@code ready} 且已完成试聊（{@code previewed}），切换店铺 {@code active_id} 并记录发布审计字段。 */
    @Transactional
    public State publish(MerchantIdentity merchant, String id) {
        String shop = merchant.tenantId();
        lock(shop);
        String version = version(id);
        State before = state(shop);
        if (version.equals(before.activeVersion())) return before;
        Draft draft = draft(shop, version);
        if (!draft.buildStatus().equals("ready")) throw notReady();
        if (!draft.previewed()) throw new ResponseStatusException(HttpStatus.CONFLICT, "请先试聊当前草稿。");
        jdbc.update("UPDATE shop_assistant_settings SET active_id = ? WHERE shop_id = ?", version, shop);
        jdbc.update("""
                UPDATE shop_assistant_policy SET published_at = CURRENT_TIMESTAMP(6), published_by = ?
                WHERE id = ? AND shop_id = ?
                """, merchant.username(), version, shop);
        return state(shop);
    }

    @Transactional
    public State enable(String shop, boolean enabled) {
        lock(shop);
        jdbc.update("UPDATE shop_assistant_settings SET enabled = ? WHERE shop_id = ?", enabled, shop);
        return state(shop);
    }

    /**
     * 每 1.5 秒轮询构建下一份待索引的当前草稿：
     * 通过 CAS 推迟 {@code build_after} 90 秒抢占构建权（若实例崩溃 90 秒后可被其他节点自动接管重试），同步推送至 Python Agent 更新索引状态。
     */
    @Scheduled(fixedDelay = 1500)
    public void buildNext() {
        Build build = jdbc.query("""
                SELECT p.id, p.shop_id, p.content FROM shop_assistant_policy p
                JOIN shop_assistant_settings s ON s.shop_id = p.shop_id AND s.draft_id = p.id
                WHERE p.build_status = 'pending' AND p.build_after <= CURRENT_TIMESTAMP(6)
                ORDER BY p.build_after, p.id LIMIT 1
                """, (row, index) -> new Build(new AssistantAgentClient.PolicyScope(row.getString(2), row.getString(1)),
                json.readValue(row.getString(3), Content.class))).stream().findFirst().orElse(null);
        if (build == null) return;
        String id = build.scope().versionId();
        int claimed = jdbc.update("""
                UPDATE shop_assistant_policy SET build_after = TIMESTAMPADD(SECOND, 90, CURRENT_TIMESTAMP(6))
                WHERE id = ? AND build_status = 'pending' AND build_after <= CURRENT_TIMESTAMP(6)
                """, id);
        if (claimed == 0) return;
        String status = "ready";
        try {
            agent.buildPolicy(build);
        } catch (RuntimeException failure) {
            LOG.warn("Policy build {} failed ({})", id, failure.getClass().getSimpleName());
            status = "failed";
        }
        jdbc.update("UPDATE shop_assistant_policy SET build_status = ? WHERE id = ? AND build_status = 'pending'", status, id);
    }

    private void lock(String shop) {
        jdbc.update("INSERT IGNORE INTO shop_assistant_settings (shop_id, enabled) VALUES (?, TRUE)", shop);
        jdbc.queryForObject("SELECT shop_id FROM shop_assistant_settings WHERE shop_id = ? FOR UPDATE", String.class, shop);
    }

    private Draft draft(String shop, String id) {
        String requested = version(id);
        Draft draft = state(shop).draft();
        if (draft == null || !draft.id().equals(requested)) throw stale();
        return draft;
    }

    private static String version(String id) {
        return OrderService.uuid(id, "政策版本编号无效。");
    }

    private static Content normalize(Content content) {
        if (content == null || content.faqs() == null || content.faqs().size() > 30) throw bad("最多可保存 30 条 FAQ。");
        var questions = new HashSet<String>();
        var faqs = content.faqs().stream().map(entry -> {
            if (entry == null) throw bad("请填写完整的 FAQ。");
            String question = text(entry.question(), 120);
            String answer = text(entry.answer(), 500);
            if (question.isBlank() || answer.isBlank()) throw bad("每条 FAQ 都需要问题和答案。");
            if (!questions.add(question.toLowerCase(Locale.ROOT))) throw bad("FAQ 问题重复，请合并后保存。");
            return new Faq(question, answer);
        }).toList();
        return new Content(text(content.shipping(), 300), text(content.carrier(), 300),
                text(content.freeShipping(), 300), text(content.afterSales(), 500), faqs);
    }

    private static String text(String value, int max) {
        String clean = value == null ? "" : value.strip();
        if (clean.length() > max) throw bad("填写内容超过字数上限。");
        return clean;
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException stale() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "草稿版本已更新，请刷新后重试。");
    }

    private static ResponseStatusException notReady() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "请等待草稿索引构建完成。");
    }

    record Faq(String question, String answer) {}
    private record Live(boolean enabled, String version) {
        AssistantAgentClient.PolicyScope scope(String shop) {
            return enabled && version != null ? new AssistantAgentClient.PolicyScope(shop, version) : null;
        }
    }
    record Content(String shipping, String carrier, String freeShipping, String afterSales, List<Faq> faqs) {}
    record Save(String expectedDraftId, Content content) {}
    record Draft(String id, Content content, String buildStatus, boolean previewed) {}
    record State(boolean enabled, String activeVersion, Draft draft) {}
    record Build(AssistantAgentClient.PolicyScope scope, Content content) {}
    record Preview(String versionId, String reply, List<AssistantAgentClient.Citation> citations) {}
}
