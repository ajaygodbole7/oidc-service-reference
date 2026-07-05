package com.example.commerce.catalog.domain;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class CatalogValueObjectTest {

  @Test
  void money_rejects_negative_amounts() {
    assertThatThrownBy(() -> Money.usd("-0.01"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("non-negative");
  }

  @Test
  void sku_rejects_values_longer_than_the_database_column() {
    assertThatThrownBy(() -> new Sku("S".repeat(Sku.MAX_LENGTH + 1)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("at most");
  }

  @Test
  void product_name_rejects_values_longer_than_the_database_column() {
    assertThatThrownBy(() -> new ProductName("P".repeat(ProductName.MAX_LENGTH + 1)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("at most");
  }
}
