package com.commerceai.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.security.Principal;

/**
 * 平台端与商家端会话探针、CSRF 令牌下发及商家自助改密控制器。
 * 所有响应均设置 {@code Cache-Control: no-store}，严禁浏览器或中间层缓存敏感会话与令牌信息。
 */
@RestController
public class SessionController {
    private static final int PASSWORD_MIN_LENGTH = 8;
    private final AccountCredentialsRepository accounts;
    private final PasswordEncoder passwords;

    public SessionController(AccountCredentialsRepository accounts, PasswordEncoder passwords) {
        this.accounts = accounts;
        this.passwords = passwords;
    }

    /** 下发商家端（{@code /api/session/csrf}）或平台端（{@code /api/platform/csrf}）当前作用域的 CSRF 令牌。 */
    @GetMapping({"/api/session/csrf", "/api/platform/csrf"})
    public ResponseEntity<SessionCsrf> csrf(CsrfToken token) {
        return noStore(new SessionCsrf(token.getHeaderName(), token.getParameterName(), token.getToken()));
    }

    /** 查询平台管理员当前登录态与 CSRF 令牌。 */
    @GetMapping("/api/platform/session")
    public ResponseEntity<PlatformSession> platformSession(Principal principal, CsrfToken token) {
        return noStore(new PlatformSession(principal.getName(), token.getHeaderName(), token.getParameterName(), token.getToken()));
    }

    /** 查询商家当前登录身份、入驻审核状态、店铺名称、强制改密标记与 CSRF 令牌。 */
    @GetMapping("/api/merchant/session")
    public ResponseEntity<MerchantSession> merchantSession(HttpServletRequest request, CsrfToken token) {
        var merchant = MerchantIdentity.require(request);
        return noStore(new MerchantSession(merchant.username(), merchant.tenantId(), merchant.shopName(),
                merchant.approvalStatus(), merchant.shopReady(), merchant.reviewReason(),
                token.getHeaderName(), token.getParameterName(), token.getToken(), merchant.mustChangePassword()));
    }

    /**
     * 商家修改登录密码（兼容首次临时密码强制改密与日常主动改密）：
     * - 校验新密码不少于 8 个 Unicode 码点且不超过 BCrypt 72 字节上限；
     * - 非强制改密场景必须核验当前密码，且新密码不得与旧密码/临时密码重复；
     * - 更新成功后数据库 {@code session_version} 自增，并主动退出当前商家端会话要求重新登录。
     */
    @PostMapping("/api/merchant/session/password")
    public ResponseEntity<Void> changePassword(@RequestBody PasswordChange body, Authentication authentication,
                                               HttpServletRequest request, HttpServletResponse response) {
        var merchant = MerchantIdentity.require(request);
        String password = body.password();
        if (!SecurityConfig.fitsPasswordEncoding(password) || password.isBlank()
                || password.codePointCount(0, password.length()) < PASSWORD_MIN_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "新密码至少输入 8 个字符，且不得超过 72 字节。");
        }

        var current = accounts.findCredentials(merchant.username())
                .filter(account -> merchant.matches(account.access())).orElse(null);
        if (current == null) return staleSession(request, response, authentication);
        String currentHash = current.passwordHash();
        if (!merchant.mustChangePassword()) {
            String currentPassword = body.currentPassword();
            if (currentPassword == null || currentPassword.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请输入当前密码。");
            }
            if (!SecurityConfig.fitsPasswordEncoding(currentPassword) || !passwords.matches(currentPassword, currentHash)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "当前密码错误。");
            }
        }
        if (passwords.matches(password, currentHash)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, merchant.mustChangePassword()
                    ? "新密码不能与临时密码相同。" : "新密码不能与当前密码相同。");
        }

        if (!accounts.replacePassword(merchant, passwords.encode(password))) {
            return staleSession(request, response, authentication);
        }
        SessionScope.MERCHANT.end(request, response, authentication);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    private static ResponseEntity<Void> staleSession(HttpServletRequest request, HttpServletResponse response,
                                                      Authentication authentication) {
        SessionScope.MERCHANT.end(request, response, authentication);
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).cacheControl(CacheControl.noStore()).build();
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    public record SessionCsrf(String csrfHeader, String csrfParameter, String csrfToken) {}
    public record PlatformSession(String username, String csrfHeader, String csrfParameter, String csrfToken) {}
    public record MerchantSession(String username, String tenantId, String shopName, String approvalStatus,
                                  boolean shopReady, String reviewReason, String csrfHeader, String csrfParameter,
                                  String csrfToken, boolean mustChangePassword) {}
    public record PasswordChange(String password, String currentPassword) {
        @Override
        public String toString() {
            return "PasswordChange[password=[PROTECTED], currentPassword=[PROTECTED]]";
        }
    }
}
