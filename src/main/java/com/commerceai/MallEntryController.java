package com.commerceai;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.regex.Pattern;

@RestController
public class MallEntryController {
    public static final String MERCHANT_PAGE = "/live.html";
    private static final Pattern SHOP_ID = Pattern.compile("[a-z0-9-]{1,32}");

    @GetMapping({"/", "/index.html"})
    public ResponseEntity<Void> home(@RequestParam(name = "shop", required = false) String shop) {
        if (shop == null || !SHOP_ID.matcher(shop).matches()) return redirect(MERCHANT_PAGE);
        return redirect(MERCHANT_PAGE + "#shop/" + shop);
    }

    @GetMapping({"/login", "/logout"})
    public ResponseEntity<Void> merchantSignIn() {
        return redirect(MERCHANT_PAGE);
    }

    private static ResponseEntity<Void> redirect(String destination) {
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(destination)).build();
    }
}
