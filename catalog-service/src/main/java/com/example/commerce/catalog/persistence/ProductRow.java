package com.example.commerce.catalog.persistence;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Spring Data JDBC row for the {@code products} table. Kept separate from the domain
 * {@code Product} so the domain stays free of persistence annotations.
 *
 * <p>The id is a business-assigned key, so it cannot drive insert-vs-update on its own — a
 * manually-set {@code @Id} always looks "existing" to Spring Data JDBC. The {@code @Version} field
 * does the dispatch instead: {@code version == null} is an INSERT (stamped to 0), a non-null
 * version is an UPDATE emitted as {@code WHERE version = ?} that bumps the version. That predicate
 * is the lost-update guard between concurrent merchant writes; a stale version updates zero rows
 * and Spring Data raises {@code OptimisticLockingFailureException}. Mirrors {@code CartRow}.
 */
@Table("products")
record ProductRow(
    @Id String id,
    String sku,
    String name,
    @Column("price_amount") BigDecimal priceAmount,
    @Column("price_currency") String priceCurrency,
    @Column("inventory_status") String inventoryStatus,
    @Column("store_id") String storeId,
    @Version @Nullable Long version) {
}
