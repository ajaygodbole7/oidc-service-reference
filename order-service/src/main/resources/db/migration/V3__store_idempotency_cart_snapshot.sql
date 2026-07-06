-- Persist the cart snapshot alongside each idempotency claim so a checkout replay re-prices from
-- the exact cart that was claimed (not a re-read of the live cart) and can be validated against the
-- original request fingerprint.
--
-- order_idempotency is a runtime dedup table (V1 creates it empty and seeds only orders/order_lines),
-- so it holds no rows when this migration runs: the snapshot is mandatory for every row the
-- application writes, and NOT NULL needs no backfill default. Deliberately no fabricated default —
-- inventing a placeholder snapshot would misrepresent the original request (its fingerprint would
-- never match on replay, turning a legitimate idempotent retry into a spurious 409). Against a
-- populated pre-feature table this ALTER instead fails loudly, forcing a deliberate backfill rather
-- than silently authorizing payment for a fabricated cart.
ALTER TABLE order_idempotency
    ADD COLUMN snapshot_cart_id VARCHAR(255) NOT NULL,
    ADD COLUMN snapshot_lines_json TEXT NOT NULL;
