-- Run against the selected mall database with all application writers stopped.
-- Take a backup first. The script can be rerun after an interruption.
CREATE TABLE IF NOT EXISTS product_number_sequence (
    tenant_id VARCHAR(32) PRIMARY KEY,
    next_product_no BIGINT UNSIGNED NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

SET @ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema = DATABASE() AND table_name = 'product' AND column_name = 'product_no'),
    'DO 0',
    'ALTER TABLE product ADD COLUMN product_no INT UNSIGNED NULL AFTER tenant_id'
);
PREPARE migration_ddl FROM @ddl;
EXECUTE migration_ddl;
DEALLOCATE PREPARE migration_ddl;

START TRANSACTION;

WITH numbered AS (
    SELECT p.id,
           COALESCE(s.last_no, 0) + ROW_NUMBER() OVER (PARTITION BY p.tenant_id ORDER BY p.created_at, p.id) AS new_no
    FROM product p
    LEFT JOIN (
        SELECT tenant_id, MAX(product_no) AS last_no
        FROM product
        WHERE product_no IS NOT NULL
        GROUP BY tenant_id
    ) s ON s.tenant_id = p.tenant_id
    WHERE p.product_no IS NULL
)
UPDATE product p JOIN numbered n ON n.id = p.id
SET p.product_no = n.new_no;

INSERT INTO product_number_sequence (tenant_id, next_product_no)
SELECT shop_number.tenant_id, shop_number.next_no
FROM (
    SELECT tenant_id, MAX(product_no) + 1 AS next_no
    FROM product
    GROUP BY tenant_id
) shop_number
ON DUPLICATE KEY UPDATE next_product_no = GREATEST(product_number_sequence.next_product_no, shop_number.next_no);

COMMIT;

SET @ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema = DATABASE() AND table_name = 'product'
                AND column_name = 'product_no' AND is_nullable = 'YES'),
    'ALTER TABLE product MODIFY COLUMN product_no INT UNSIGNED NOT NULL,
         ADD UNIQUE KEY product_tenant_no_unique (tenant_id, product_no),
         ADD CONSTRAINT product_no_positive CHECK (product_no > 0)',
    'DO 0'
);
PREPARE migration_ddl FROM @ddl;
EXECUTE migration_ddl;
DEALLOCATE PREPARE migration_ddl;
