ALTER TABLE platform_account
    DROP CHECK platform_account_role_check;

ALTER TABLE platform_account
    ADD CONSTRAINT platform_account_role_check CHECK (
        (role = 'MERCHANT' AND (shop_id IS NULL OR shop_id <> '')) OR
        (role = 'PLATFORM_ADMIN' AND shop_id IS NULL)
    );

ALTER TABLE platform_shop
    ADD COLUMN approval_status VARCHAR(12) NOT NULL DEFAULT 'approved' AFTER enabled,
    ADD COLUMN review_reason VARCHAR(200) NULL AFTER last_status_reason,
    ADD COLUMN reviewed_by VARCHAR(40) NULL AFTER review_reason,
    ADD COLUMN reviewed_at TIMESTAMP(6) NULL AFTER reviewed_by,
    ADD CONSTRAINT platform_shop_approval_status_check CHECK (
        approval_status IN ('pending', 'approved', 'rejected')
    ),
    ADD CONSTRAINT platform_shop_approval_enabled_check CHECK (
        approval_status = 'approved' OR enabled = FALSE
    ),
    ADD INDEX platform_shop_approval_idx (approval_status, created_at DESC, id ASC);
