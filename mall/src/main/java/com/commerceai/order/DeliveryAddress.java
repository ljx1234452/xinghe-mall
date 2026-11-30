package com.commerceai.order;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * 收货地址值对象（供地址簿管理与订单快照落库共用）。
 *
 * <p>重写 {@link #toString()} 脱敏输出 {@code DeliveryAddress[protected]}，防止收件人姓名、手机号与详细住址意外打入日志。
 */
record DeliveryAddress(String recipient, String phone, String address) {
    /** 去除首尾空白并校验收货人（≤40 字符）、中国大陆 11 位手机号（{@code 1\d{10}}）及详细地址（≤180 字符），返回规范化后的新实例。 */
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
