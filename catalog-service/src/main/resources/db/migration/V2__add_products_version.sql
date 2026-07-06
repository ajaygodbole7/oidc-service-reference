-- Optimistic-lock counter for products, mirroring carts.version. NOT NULL DEFAULT 0 so the
-- existing V1 seed rows (which predate this column) and any raw insert land at version 0; Spring
-- Data JDBC drives it from ProductRow.@Version thereafter (WHERE version = ? on update, bumped on
-- success). Without it two concurrent merchant PUTs silently last-write-wins; with it the stale
-- writer's UPDATE matches zero rows and surfaces as a 409.
ALTER TABLE products ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
