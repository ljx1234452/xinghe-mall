-- Back up the selected mall database and stop the application before upgrading.
SET @ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema = DATABASE() AND table_name = 'support_thread' AND column_name = 'customer_deleted_through'),
    'DO 0',
    'ALTER TABLE support_thread ADD COLUMN customer_deleted_through BIGINT NULL,
         ADD COLUMN merchant_deleted_through BIGINT NULL,
         DROP INDEX support_thread_active_idx, DROP COLUMN active_slot,
         ADD KEY support_thread_shop_customer_idx (customer_id, shop_id, last_message)'
);
PREPARE migration_ddl FROM @ddl;
EXECUTE migration_ddl;
DEALLOCATE PREPARE migration_ddl;

SET @ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema = DATABASE() AND table_name = 'assistant_thread' AND column_name = 'deleted_at'),
    'DO 0',
    'ALTER TABLE assistant_thread ADD COLUMN deleted_at TIMESTAMP(6) NULL,
         DROP INDEX assistant_thread_customer_idx,
         ADD KEY assistant_thread_customer_list_idx (customer_id, deleted_at, updated_at)'
);
PREPARE migration_ddl FROM @ddl;
EXECUTE migration_ddl;
DEALLOCATE PREPARE migration_ddl;
