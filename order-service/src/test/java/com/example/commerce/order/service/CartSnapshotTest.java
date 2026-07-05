package com.example.commerce.order.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.commerce.order.domain.CartId;
import com.example.commerce.web.error.BusinessRuleException;
import java.util.List;
import org.junit.jupiter.api.Test;

class CartSnapshotTest {

  @Test
  void empty_cart_at_checkout_is_a_422_business_rule_not_a_generic_400() {
    assertThatThrownBy(() -> new CartSnapshot(new CartId("alice-cart"), List.of()))
        .isInstanceOf(BusinessRuleException.class)
        .hasMessageContaining("cart is empty")
        .extracting(e -> ((BusinessRuleException) e).slug())
        .isEqualTo("cart-empty");
  }
}
