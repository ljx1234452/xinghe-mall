CREATE TABLE IF NOT EXISTS product (
    id CHAR(36) PRIMARY KEY,
    tenant_id VARCHAR(32) NOT NULL,
    product_no INT UNSIGNED NOT NULL,
    name VARCHAR(80) NOT NULL,
    price_cents INT NOT NULL CHECK (price_cents > 0),
    stock INT NOT NULL CHECK (stock >= 0),
    published BOOLEAN NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    image_url MEDIUMTEXT NOT NULL,
    description VARCHAR(500) NOT NULL DEFAULT '',
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    KEY product_tenant_catalog_idx (tenant_id, published, updated_at, created_at),
    UNIQUE KEY product_tenant_no_unique (tenant_id, product_no),
    CONSTRAINT product_no_positive CHECK (product_no > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS product_number_sequence (
    tenant_id VARCHAR(32) PRIMARY KEY,
    next_product_no BIGINT UNSIGNED NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS product_variant (
    id CHAR(36) PRIMARY KEY,
    product_id CHAR(36) NOT NULL,
    name VARCHAR(80) NOT NULL,
    price_cents INT NOT NULL CHECK (price_cents > 0),
    stock INT NOT NULL CHECK (stock >= 0),
    image_url MEDIUMTEXT NOT NULL,
    position INT NOT NULL CHECK (position >= 0),
    KEY product_variant_order_idx (product_id, position, id),
    KEY product_variant_price_idx (product_id, price_cents)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS platform_shop (
    id VARCHAR(32) PRIMARY KEY,
    name VARCHAR(50) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    access_version BIGINT NOT NULL DEFAULT 0,
    last_status_at TIMESTAMP(6) NULL,
    last_status_operator VARCHAR(40) NULL,
    last_status_reason VARCHAR(200) NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS platform_account (
    username VARCHAR(40) PRIMARY KEY,
    shop_id VARCHAR(32),
    role VARCHAR(16) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    must_change_password BOOLEAN NOT NULL DEFAULT FALSE,
    session_version BIGINT NOT NULL DEFAULT 0,
    UNIQUE KEY platform_account_shop_idx (shop_id),
    CONSTRAINT platform_account_role_check CHECK (
        (role = 'MERCHANT' AND shop_id IS NOT NULL) OR
        (role = 'PLATFORM_ADMIN' AND shop_id IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS platform_audit (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    operation VARCHAR(32) NOT NULL,
    target VARCHAR(40) NOT NULL,
    operator VARCHAR(40) NOT NULL,
    result VARCHAR(16) NOT NULL,
    reason VARCHAR(200) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    KEY platform_audit_target_idx (target, created_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS customer_account (
    id CHAR(36) PRIMARY KEY,
    username VARCHAR(40) NOT NULL UNIQUE,
    nickname VARCHAR(24) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS customer_account_access (
    customer_id CHAR(36) PRIMARY KEY,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    session_version BIGINT NOT NULL DEFAULT 0
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS customer_cart_item (
    id CHAR(36) PRIMARY KEY,
    customer_id CHAR(36) NOT NULL,
    shop_id VARCHAR(32) NOT NULL,
    product_id CHAR(36) NOT NULL,
    variant_key VARCHAR(36) NOT NULL,
    quantity INT NOT NULL CHECK (quantity > 0),
    UNIQUE KEY cart_customer_product_variant (customer_id, product_id, variant_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS customer_cart_add_request (
    customer_id CHAR(36) NOT NULL,
    request_id CHAR(36) NOT NULL,
    id CHAR(36) NOT NULL,
    shop_id VARCHAR(32) NOT NULL,
    product_id CHAR(36) NOT NULL,
    variant_key VARCHAR(36) NOT NULL,
    added_quantity INT NOT NULL,
    quantity INT NOT NULL,
    PRIMARY KEY (customer_id, request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS customer_address (
    id CHAR(36) PRIMARY KEY,
    customer_id CHAR(36) NOT NULL,
    recipient VARCHAR(40) NOT NULL,
    phone VARCHAR(11) NOT NULL,
    address VARCHAR(180) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    KEY customer_address_owner_idx (customer_id, updated_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS mall_order (
    number CHAR(36) PRIMARY KEY,
    customer_id CHAR(36) NOT NULL,
    shop_id VARCHAR(32) NOT NULL,
    request_id CHAR(36) NOT NULL,
    status VARCHAR(12) NOT NULL,
    total_cents BIGINT NOT NULL,
    recipient VARCHAR(40) NOT NULL,
    phone VARCHAR(11) NOT NULL,
    address VARCHAR(180) NOT NULL,
    carrier VARCHAR(40),
    tracking VARCHAR(48),
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    shipped_at TIMESTAMP(6) NULL,
    closed_at TIMESTAMP(6) NULL,
    UNIQUE KEY order_request_idx (customer_id, request_id),
    KEY order_customer_idx (customer_id, created_at),
    KEY order_shop_idx (shop_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS mall_order_cancellation (
    order_number CHAR(36) PRIMARY KEY,
    cancelled_by VARCHAR(8) NOT NULL CHECK (cancelled_by IN ('customer', 'merchant')),
    reason VARCHAR(200) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS mall_order_cancel_request (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    order_number CHAR(36) NOT NULL,
    status VARCHAR(10) NOT NULL CHECK (status IN ('pending', 'approved', 'rejected')),
    reason VARCHAR(200) NOT NULL,
    review_reason VARCHAR(200),
    requested_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    reviewed_at TIMESTAMP(6) NULL,
    active_order CHAR(36) GENERATED ALWAYS AS (CASE WHEN status = 'pending' THEN order_number END) STORED,
    UNIQUE KEY cancel_request_active_idx (active_order),
    KEY cancel_request_history_idx (order_number, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS mall_order_item (
    order_number CHAR(36) PRIMARY KEY,
    product_id CHAR(36) NOT NULL,
    variant_id CHAR(36),
    shop_name VARCHAR(50) NOT NULL,
    item_name VARCHAR(80) NOT NULL,
    variant_name VARCHAR(80),
    price_cents INT NOT NULL,
    quantity INT NOT NULL,
    KEY order_item_product_idx (product_id, order_number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS mall_order_line (
    order_number CHAR(36) NOT NULL,
    line_number INT NOT NULL,
    product_id CHAR(36) NOT NULL,
    variant_id CHAR(36),
    shop_name VARCHAR(50) NOT NULL,
    item_name VARCHAR(80) NOT NULL,
    variant_name VARCHAR(80),
    price_cents INT NOT NULL,
    quantity INT NOT NULL,
    PRIMARY KEY (order_number, line_number),
    KEY order_line_product_idx (product_id, order_number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS mall_after_sale (
    id CHAR(36) PRIMARY KEY,
    order_number CHAR(36) NOT NULL,
    line_number INT NOT NULL,
    status VARCHAR(12) NOT NULL CHECK (status IN ('pending', 'accepted', 'rejected', 'resolved')),
    reason VARCHAR(24) NOT NULL,
    description VARCHAR(500) NOT NULL,
    type VARCHAR(20) NOT NULL DEFAULT 'after_sale' CHECK (type IN ('refund_only', 'return_refund', 'after_sale')),
    refund_cents BIGINT NOT NULL DEFAULT 0 CHECK (refund_cents >= 0),
    result VARCHAR(500),
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    accepted_at TIMESTAMP(6) NULL,
    closed_at TIMESTAMP(6) NULL,
    active_line INT GENERATED ALWAYS AS (CASE WHEN status IN ('pending', 'accepted') THEN line_number END) STORED,
    UNIQUE KEY after_sale_active_line_idx (order_number, active_line),
    KEY after_sale_order_idx (order_number, created_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS support_thread (
    id CHAR(36) PRIMARY KEY,
    customer_id CHAR(36) NOT NULL,
    shop_id VARCHAR(32) NOT NULL,
    status VARCHAR(12) NOT NULL CHECK (status IN ('waiting', 'replied', 'closed')),
    last_message BIGINT NOT NULL DEFAULT 0,
    customer_seen BIGINT NOT NULL DEFAULT 0,
    merchant_seen BIGINT NOT NULL DEFAULT 0,
    customer_deleted_through BIGINT NULL,
    merchant_deleted_through BIGINT NULL,
    closed_at TIMESTAMP(6) NULL,
    KEY support_thread_shop_customer_idx (customer_id, shop_id, last_message),
    KEY support_thread_customer_idx (customer_id, last_message),
    KEY support_thread_shop_idx (shop_id, last_message)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS support_message (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    thread_id CHAR(36) NOT NULL,
    sender VARCHAR(12) NOT NULL,
    request_id CHAR(36) NOT NULL,
    body VARCHAR(500) NOT NULL,
    ref_kind VARCHAR(12),
    ref_id CHAR(36),
    ref_label VARCHAR(100),
    ref_order CHAR(36),
    sent_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY support_message_request_idx (thread_id, sender, request_id),
    KEY support_message_history_idx (thread_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS assistant_thread (
    id CHAR(36) PRIMARY KEY,
    customer_id CHAR(36) NOT NULL,
    shop_id VARCHAR(32) NULL,
    agent_thread_id CHAR(36) NOT NULL,
    context_after BIGINT NOT NULL DEFAULT 0,
    last_message BIGINT NOT NULL DEFAULT 0,
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    deleted_at TIMESTAMP(6) NULL,
    KEY assistant_thread_customer_list_idx (customer_id, shop_id, deleted_at, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS assistant_message (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    thread_id CHAR(36) NOT NULL,
    sender VARCHAR(12) NOT NULL CHECK (sender IN ('customer', 'agent')),
    request_id CHAR(36) NOT NULL,
    status VARCHAR(12) NOT NULL CHECK (status IN ('pending', 'completed', 'failed')),
    body TEXT NOT NULL,
    ref_id CHAR(36),
    payload_json MEDIUMTEXT,
    handoff_thread_id CHAR(36),
    sent_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY assistant_message_request_idx (thread_id, sender, request_id),
    KEY assistant_message_history_idx (thread_id, id),
    KEY assistant_message_pending_idx (thread_id, status, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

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

CREATE TABLE IF NOT EXISTS shop_assistant_settings (
    shop_id VARCHAR(32) PRIMARY KEY,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    draft_id CHAR(36),
    active_id CHAR(36)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS shop_assistant_policy (
    id CHAR(36) PRIMARY KEY,
    shop_id VARCHAR(32) NOT NULL,
    content MEDIUMTEXT NOT NULL,
    build_status VARCHAR(8) NOT NULL DEFAULT 'pending' CHECK (build_status IN ('pending', 'ready', 'failed')),
    build_after TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    previewed BOOLEAN NOT NULL DEFAULT FALSE,
    published_at TIMESTAMP(6),
    published_by VARCHAR(40),
    KEY shop_assistant_build_idx (build_status, build_after)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
