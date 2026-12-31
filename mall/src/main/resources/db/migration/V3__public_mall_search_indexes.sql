CREATE INDEX product_public_updated_idx ON product (published, updated_at DESC, id ASC);
CREATE INDEX platform_shop_public_idx ON platform_shop (enabled, created_at DESC, id ASC);
