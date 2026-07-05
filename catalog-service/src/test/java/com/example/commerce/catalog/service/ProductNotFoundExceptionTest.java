package com.example.commerce.catalog.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.commerce.catalog.domain.ProductId;
import org.junit.jupiter.api.Test;

class ProductNotFoundExceptionTest {

  @Test
  void strips_crlf_from_the_echoed_id_so_it_cannot_forge_log_lines() {
    var ex = new ProductNotFoundException(new ProductId("evil\r\ninjected"));
    assertThat(ex.getMessage()).doesNotContain("\n").doesNotContain("\r");
  }

  @Test
  void caps_the_length_of_the_echoed_id() {
    var ex = new ProductNotFoundException(new ProductId("x".repeat(200)));
    assertThat(ex.getMessage().length()).isLessThan(60);
  }
}
