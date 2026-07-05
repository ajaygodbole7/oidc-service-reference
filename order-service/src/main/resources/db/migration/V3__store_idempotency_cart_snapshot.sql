ALTER TABLE order_idempotency
    ADD COLUMN snapshot_cart_id VARCHAR(255) NOT NULL DEFAULT 'legacy-cart',
    ADD COLUMN snapshot_lines_json TEXT NOT NULL DEFAULT '[{"productId":"legacy-product","quantity":1,"unitPriceAmount":0.01,"unitPriceCurrency":"USD"}]';

ALTER TABLE order_idempotency
    ALTER COLUMN snapshot_cart_id DROP DEFAULT,
    ALTER COLUMN snapshot_lines_json DROP DEFAULT;
