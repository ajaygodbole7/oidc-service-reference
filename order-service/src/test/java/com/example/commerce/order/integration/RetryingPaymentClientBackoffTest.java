package com.example.commerce.order.integration;

import static com.example.commerce.order.integration.RetryingPaymentClient.backoffCeilingMillis;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RetryingPaymentClientBackoffTest {

  @Test
  void ceiling_is_exponential_up_to_2x_base_then_capped() {
    long base = 200;
    assertThat(backoffCeilingMillis(base, 1)).isEqualTo(200); // 1x base
    assertThat(backoffCeilingMillis(base, 2)).isEqualTo(400); // 2x base
    assertThat(backoffCeilingMillis(base, 3)).isEqualTo(400); // capped at 2x (not 4x)
    assertThat(backoffCeilingMillis(base, 6)).isEqualTo(400); // still capped when maxAttempts is raised
  }
}
