package com.commerceai;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.net.URI;
import java.util.regex.Pattern;

/**
 * 商城根路径与商家端传统登录路径入口控制器。
 * <p>
 * - 访问根路径 {@code /} 时：若携带合法的店铺编号（{@code [a-z0-9-]{1,32}}），302 重定向至独立 C 端商城
 *   {@code /index.html#shop/<shop>}；否则内部转发（{@code forward:/index.html}）以保留 {@code /?preview=merchant}
 *   等查询参数，并由 Spring 静态资源直接服务 {@code /index.html}（不映射 {@code /index.html} 避免转发循环）；
 * - {@code /login}、{@code /logout} GET 请求继续 302 引导至商家工作台 {@code /live.html}。
 */
@Controller
public class MallEntryController {
    public static final String MALL_PAGE = "/index.html";
    public static final String MERCHANT_PAGE = "/live.html";
    private static final Pattern SHOP_ID = Pattern.compile("[a-z0-9-]{1,32}");

    /** 根路径入口：合法 {@code shop} 参数 302 跳至对应店铺，其余转发至独立 C 端商城静态页。 */
    @GetMapping("/")
    public Object home(@RequestParam(name = "shop", required = false) String shop) {
        if (shop != null && SHOP_ID.matcher(shop).matches()) {
            return redirect(MALL_PAGE + "#shop/" + shop);
        }
        return "forward:" + MALL_PAGE;
    }

    /** 将直接通过浏览器地址栏发起的 GET {@code /login} 与 {@code /logout} 统一引导回商家工作台入口页。 */
    @GetMapping({"/login", "/logout"})
    public ResponseEntity<Void> merchantSignIn() {
        return redirect(MERCHANT_PAGE);
    }

    private static ResponseEntity<Void> redirect(String destination) {
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(destination)).build();
    }
}
