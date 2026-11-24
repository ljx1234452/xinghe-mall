package com.commerceai.order;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

record DeliveryAddress(String recipient, String phone, String address) {
    DeliveryAddress validated() {
        String name = required(recipient, 40, "收货人");
        String contact = phone == null ? "" : phone.strip();
        if (!contact.matches("1[0-9]{10}")) throw bad("请输入 11 位手机号。");
        return new DeliveryAddress(name, contact, required(address, 180, "详细地址"));
    }

    private static String required(String raw, int max, String label) {
        String value = raw == null ? "" : raw.strip();
        if (value.isEmpty() || value.codePointCount(0, value.length()) > max) throw bad("请核对" + label + "。");
        return value;
    }

    private static ResponseStatusException bad(String detail) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, detail); }

    @Override public String toString() { return "DeliveryAddress[protected]"; }
}
