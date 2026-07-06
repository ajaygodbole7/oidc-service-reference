package com.example.commerce.catalog.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * The duplicate-SKU 409 detail is echoed to the client and the WARN log line. A merchant-supplied SKU
 * (up to 255 chars, control characters allowed by {@code Sku}) must be sanitized and length-capped so
 * it cannot forge log lines or reflect unbounded input.
 */
class DuplicateSkuDetailTest {

  @Test
  void bounds_a_hostile_sku_before_it_reaches_the_conflict_detail() {
    String hostile = "S".repeat(40) + "\r\n2026-07-05 WARN forged-log-line";

    String detail = PostgresProductRepository.duplicateSkuDetail(hostile);

    assertThat(detail).doesNotContain("\n").doesNotContain("\r").doesNotContain("forged-log-line");
    assertThat(detail).isEqualTo("A product with SKU '" + "S".repeat(32) + "...' already exists.");
  }

  @Test
  void leaves_a_normal_sku_intact() {
    assertThat(PostgresProductRepository.duplicateSkuDetail("ABC-123"))
        .isEqualTo("A product with SKU 'ABC-123' already exists.");
  }
}
