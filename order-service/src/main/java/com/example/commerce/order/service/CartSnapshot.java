package com.example.commerce.order.service;

import com.example.commerce.order.domain.CartId;
import com.example.commerce.order.domain.Money;
import com.example.commerce.order.domain.OrderLine;
import com.example.commerce.web.error.BusinessRuleException;
import java.util.List;
import java.util.Objects;

public record CartSnapshot(CartId id, List<OrderLine> lines) {

  public CartSnapshot {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(lines, "lines");
    if (lines.isEmpty()) {
      // Checking out an empty cart is a normal business condition, not a malformed request:
      // surface it as 422 via the shared BusinessRuleException rather than a generic 400.
      throw new BusinessRuleException("cart-empty", "cart is empty");
    }
    lines = List.copyOf(lines);
  }

  public Money total() {
    return lines.stream()
        .map(OrderLine::lineTotal)
        .reduce(Money::plus)
        .orElse(Money.ZERO);
  }
}
