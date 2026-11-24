package com.commerceai.order;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

@Repository
public class CustomerAddressBook {
    private final JdbcTemplate jdbc;

    public CustomerAddressBook(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    List<Entry> list(String customer) {
        return jdbc.query("""
                SELECT id, recipient, phone, address FROM customer_address
                WHERE customer_id = ? ORDER BY updated_at DESC, id DESC
                """, (row, index) -> new Entry(row.getString("id"), new DeliveryAddress(
                row.getString("recipient"), row.getString("phone"), row.getString("address"))), customer);
    }

    Entry create(String customer, DeliveryAddress input) {
        DeliveryAddress address = input.validated();
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO customer_address (id, customer_id, recipient, phone, address) VALUES (?, ?, ?, ?, ?)
                """, id, customer, address.recipient(), address.phone(), address.address());
        return new Entry(id, address);
    }

    Entry update(String customer, String id, DeliveryAddress input) {
        DeliveryAddress address = input.validated();
        int changed = jdbc.update("""
                UPDATE customer_address SET recipient = ?, phone = ?, address = ?,
                    updated_at = GREATEST(CURRENT_TIMESTAMP(6), TIMESTAMPADD(MICROSECOND, 1, updated_at))
                WHERE id = ? AND customer_id = ?
                """, address.recipient(), address.phone(), address.address(), id, customer);
        requireMatch(changed);
        return new Entry(id, address);
    }

    void delete(String customer, String id) {
        requireMatch(jdbc.update("DELETE FROM customer_address WHERE id = ? AND customer_id = ?", id, customer));
    }

    private static void requireMatch(int rows) {
        if (rows != 1) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到该收货地址。");
    }

    record Entry(String id, DeliveryAddress delivery) {}
}
