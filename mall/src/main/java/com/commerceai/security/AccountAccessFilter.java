package com.commerceai.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 平台治理端与商家端请求的实时访问复核过滤器（挂载在 {@code AuthorizationFilter} 之后）。
 * <p>
 * 核心职责：
 * 1. 每次请求实时回查数据库，比对 {@link AccountPrincipal} 中的账号 {@code sessionVersion} 与店铺 {@code shopAccessVersion}；
 *    一旦账号被停用、密码被重置或已通过审核的所属店铺被关停，立即清理当前作用域会话并返回 401；
 * 2. 商家端支持未开店 -> 提交开店申请的多标签懒刷新，并通过 {@code X-Expected-Tenant} 请求头防止切换账号后误操作其他租户数据；
 * 3. 处于临时密码（{@code mustChangePassword}）状态的商家仅放行会话查询与改密接口，其余业务接口统一拦截为 403；
 * 4. 店铺未通过审核（未开店、待审核、已驳回）的商家执行 Deny-by-Default 门禁，仅放行会话、改密与入驻白名单接口，
 *    其余全部 {@code /api/merchant/**} 业务接口返回 RFC 7807 403 Forbidden（{@code Cache-Control: no-store}）；
 * 5. 校验通过后将 {@link MerchantIdentity} 绑定到当前请求属性，供下游 Controller 直接提取租户上下文。
 */
final class AccountAccessFilter extends OncePerRequestFilter {
    private static final PathPatternRequestMatcher.Builder PATHS = PathPatternRequestMatcher.withDefaults();
    static final RequestMatcher MERCHANT_API = PATHS.matcher("/api/merchant/**");
    static final RequestMatcher MERCHANT_REGISTER = PATHS.matcher(HttpMethod.POST, "/api/merchant/register");
    static final RequestMatcher PLATFORM_API = PATHS.matcher("/api/platform/**");
    static final RequestMatcher PLATFORM_CSRF = PATHS.matcher(HttpMethod.GET, "/api/platform/csrf");
    private static final RequestMatcher MERCHANT_SESSION = PATHS.matcher(HttpMethod.GET, "/api/merchant/session");
    private static final RequestMatcher CHANGE_PASSWORD = PATHS.matcher(HttpMethod.POST, "/api/merchant/session/password");
    private static final RequestMatcher ONBOARDING_GET = PATHS.matcher(HttpMethod.GET, "/api/merchant/onboarding");
    private static final RequestMatcher ONBOARDING_SUBMIT = PATHS.matcher(HttpMethod.POST, "/api/merchant/onboarding/shop");
    private static final RequestMatcher ONBOARDING_RESUBMIT = PATHS.matcher(HttpMethod.PUT, "/api/merchant/onboarding/shop");
    private final AccountCredentialsRepository accounts;
    private final SessionScope scope;

    AccountAccessFilter(AccountCredentialsRepository accounts, SessionScope scope) {
        this.accounts = accounts;
        this.scope = scope;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // 平台端仅跳过公开的 CSRF 获取接口；商家链涵盖静态页、公开 API 与自助注册入口，仅对其余 /api/merchant/** 执行复核。
        return scope == SessionScope.PLATFORM
                ? PLATFORM_CSRF.matches(request)
                : !MERCHANT_API.matches(request) || MERCHANT_REGISTER.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        AccountPrincipal principal = authentication != null && authentication.getPrincipal() instanceof AccountPrincipal p ? p : null;
        var access = principal != null
                ? accounts.findAccess(principal.getUsername()).filter(principal::matches).orElse(null)
                : null;
        // 版本号失配或账号/店铺已被禁用：仅清除当前端的会话状态，保留同浏览器其他端的登录态
        if (access == null) {
            scope.end(request, response, authentication);
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }

        if (scope == SessionScope.MERCHANT) {
            // 多标签懒刷新：另一标签页刚提交开店申请时，将擦除凭据的新 Principal 同步回当前会话
            if (principal.needsShopRefresh(access)) {
                MerchantSessionSupport.refreshPrincipal(request, response, access);
            }
            // 前端传入期望租户头时，防止同一浏览器切换商家登录态后跨店串写
            String expectedTenant = request.getHeader("X-Expected-Tenant");
            if (expectedTenant != null && !expectedTenant.equals(access.shopId())) {
                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                return;
            }
            // 首次登录或重置密码后未完成改密前，锁定除会话读取与改密以外的一切商家后台接口
            if (access.mustChangePassword() && !MERCHANT_SESSION.matches(request) && !CHANGE_PASSWORD.matches(request)) {
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                return;
            }
            // 店铺尚未通过审核前，Deny-by-Default 拦截全部业务接口，仅放行会话、改密与入驻申请白名单
            if (!access.canAccessShopOperations() && !isOnboardingAllowed(request)) {
                writeForbiddenProblem(response, access);
                return;
            }
            MerchantIdentity.bind(request, access);
        }
        chain.doFilter(request, response);
    }

    private static boolean isOnboardingAllowed(HttpServletRequest request) {
        return MERCHANT_SESSION.matches(request)
                || CHANGE_PASSWORD.matches(request)
                || ONBOARDING_GET.matches(request)
                || ONBOARDING_SUBMIT.matches(request)
                || ONBOARDING_RESUBMIT.matches(request);
    }

    private static void writeForbiddenProblem(HttpServletResponse response, AccountCredentialsRepository.Access access)
            throws IOException {
        String detail = switch (access.onboardingStatus()) {
            case "none" -> "请先提交店铺入驻申请并等待平台审核通过后再使用商家后台功能。";
            case AccountCredentialsRepository.Access.PENDING -> "店铺入驻申请正在平台审核中，审核通过后方可使用商家后台功能。";
            case AccountCredentialsRepository.Access.REJECTED -> "店铺入驻申请已被驳回，请修改店铺名称后重新提交并等待审核通过。";
            default -> "当前店铺暂未通过审核，无法使用商家后台功能。";
        };
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("""
                {"type":"about:blank","title":"Forbidden","status":403,"detail":"%s"}
                """.formatted(detail));
    }
}
