package com.example.commerce.web.error;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class BoundedTextTest {

  @Test
  void short_text_passes_through() {
    assertThat(BoundedText.of("alice-cart")).isEqualTo("alice-cart");
  }

  @Test
  void line_breaks_are_replaced_so_a_hostile_value_cannot_forge_a_log_line() {
    assertThat(BoundedText.of("id\r\nWARN forged")).isEqualTo("id WARN forged");
  }

  @Test
  void long_text_is_capped_with_a_suffix() {
    assertThat(BoundedText.of("x".repeat(40))).isEqualTo("x".repeat(32) + "...");
  }
}
