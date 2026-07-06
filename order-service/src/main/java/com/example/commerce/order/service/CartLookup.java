package com.example.commerce.order.service;

import com.example.commerce.order.domain.CartId;
import java.util.Optional;

public interface CartLookup {

  Optional<CartSnapshot> findCurrentCartForSubject(String subject);

  /**
   * Best-effort, post-commit cart clear. Callers invoke this only after the order is durable and
   * payment is authorized, so implementations MUST NOT throw on a missing cart, an id mismatch, or a
   * transient outage — a failure here would report a committed, charged order as failed. The cart is
   * authoritative-by-subject and self-corrects on the next checkout.
   */
  default void clearCurrentCartForSubject(String subject, CartId cartId) {
  }
}
