package com.commerceai;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.regex.Pattern;

/**
 * 商城根路径与商家端传统登录路径入口重定向控制器。
 * 统一将根访问及 `/login`、`/logout` GET 请求引导至前端单页壳 `/live.html`，
 * 并对可选的 `shop` 参数做严格白名单校验以防止开放重定向或异常锚点注入。
 */
@RestController
public class MallEntryController {
    public static final String MERCHANT_PAGE = "/live.html";
    private static final Pattern SHOP_ID = Pattern.compile("[a-z0-9-]{1,32}");

    /** 访问根路径时，若携带合法的店铺编号则重定向至对应店铺哈希路由，否则进入默认首页。 */
    @GetMapping({"/", "/index.html"})
    public ResponseEntity<Void> home(@RequestParam(name = "shop", required = false) String shop) {
        if (shop == null || !SHOP_ID.matcher(shop).matches()) return redirect(MERCHANT_PAGE);
        return redirect(MERCHANT_PAGE + "#shop/" + shop);
    }

    /** 将直接通过浏览器地址栏发起的 GET `/login` 与 `/logout` 统一引导回商家工作台入口页。 */
    @GetMapping({"/login", "/logout"})
    public ResponseEntity<Void> merchantSignIn() {
        return redirect(MERCHANT_PAGE);
    }

    private static ResponseEntity<Void> redirect(String destination) {
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(destination)).build();
    }
}
