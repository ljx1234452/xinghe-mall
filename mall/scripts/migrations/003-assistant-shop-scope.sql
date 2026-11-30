-- Apply after 002-support-conversations.sql. Existing conversations keep platform scope.
SET @ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema = DATABASE() AND table_name = 'assistant_thread' AND column_name = 'shop_id'),
    'DO 0',
    'ALTER TABLE assistant_thread ADD COLUMN shop_id VARCHAR(32) NULL AFTER customer_id,
         DROP INDEX assistant_thread_customer_list_idx,
         ADD KEY assistant_thread_customer_list_idx (customer_id, shop_id, deleted_at, updated_at)'
);
PREPARE migration_ddl FROM @ddl;
EXECUTE migration_ddl;
DEALLOCATE PREPARE migration_ddl;
