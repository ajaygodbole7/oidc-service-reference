package com.example.commerce.catalog.domain;

import org.jspecify.annotations.Nullable;

public record Product(
    ProductId id,
    Sku sku,
    ProductName name,
    Money price,
    InventoryStatus inventoryStatus,
    StoreId storeId,
    @Nullable Long version) {

  public Product {
    if (id == null) {
      throw new IllegalArgumentException("product id is required");
    }
    if (sku == null) {
      throw new IllegalArgumentException("sku is required");
    }
    if (name == null) {
      throw new IllegalArgumentException("product name is required");
    }
    if (price == null) {
      throw new IllegalArgumentException("price is required");
    }
    if (inventoryStatus == null) {
      throw new IllegalArgumentException("inventory status is required");
    }
    if (storeId == null) {
      throw new IllegalArgumentException("store id is required");
    }
  }

  /** A new product with no persisted row yet: version is null so the first save inserts. */
  public Product(
      ProductId id,
      Sku sku,
      ProductName name,
      Money price,
      InventoryStatus inventoryStatus,
      StoreId storeId) {
    this(id, sku, name, price, inventoryStatus, storeId, null);
  }

  /**
   * A mutated copy for the merchant PUT flow. The optimistic-lock version is carried through
   * unchanged so the persisted {@code UPDATE ... WHERE version = ?} bites: two merchants that both
   * loaded the same version cannot both win.
   */
  public Product update(ProductName nextName, Money nextPrice, InventoryStatus nextInventoryStatus) {
    return new Product(id, sku, nextName, nextPrice, nextInventoryStatus, storeId, version);
  }
}
