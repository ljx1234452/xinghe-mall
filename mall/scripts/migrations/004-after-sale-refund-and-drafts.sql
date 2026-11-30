-- Apply before starting the updated mall against an existing database.
ALTER TABLE mall_after_sale MODIFY COLUMN reason VARCHAR(24) NOT NULL;

SET @ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE()
            AND table_name = 'mall_after_sale' AND column_name = 'type'),
    'DO 0',
    'ALTER TABLE mall_after_sale ADD COLUMN type VARCHAR(20) NOT NULL DEFAULT ''after_sale''
         CHECK (type IN (''refund_only'', ''return_refund'', ''after_sale''))'
);
PREPARE migration_ddl FROM @ddl;
EXECUTE migration_ddl;
DEALLOCATE PREPARE migration_ddl;

SET @ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE()
            AND table_name = 'mall_after_sale' AND column_name = 'refund_cents'),
    'DO 0',
    'ALTER TABLE mall_after_sale ADD COLUMN refund_cents BIGINT NOT NULL DEFAULT 0 CHECK (refund_cents >= 0)'
);
PREPARE migration_ddl FROM @ddl;
EXECUTE migration_ddl;
DEALLOCATE PREPARE migration_ddl;

CREATE TABLE IF NOT EXISTS assistant_action_draft (
    id CHAR(36) PRIMARY KEY,
    customer_id CHAR(36) NOT NULL,
    thread_id CHAR(36) NOT NULL,
    shop_id VARCHAR(32) NOT NULL,
    request_id CHAR(36) NOT NULL,
    kind VARCHAR(16) NOT NULL CHECK (kind IN ('cancel_order', 'after_sale')),
    order_number CHAR(36) NOT NULL,
    line_number INT,
    after_sale_type VARCHAR(20),
    refund_cents BIGINT NOT NULL CHECK (refund_cents >= 0),
    reason VARCHAR(200) NOT NULL,
    description VARCHAR(500),
    summary_json MEDIUMTEXT NOT NULL,
    status VARCHAR(10) NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'confirmed', 'cancelled', 'expired')),
    result_ref_id VARCHAR(64),
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    expires_at TIMESTAMP(6) NOT NULL,
    resolved_at TIMESTAMP(6),
    UNIQUE KEY assistant_draft_turn_idx (thread_id, request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
