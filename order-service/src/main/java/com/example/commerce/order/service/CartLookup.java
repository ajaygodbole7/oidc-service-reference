package com.example.commerce.order.service;

import com.example.commerce.order.domain.CartId;
import java.util.Optional;

public interface CartLookup {

  Optional<CartSnapshot> findCurrentCartForSubject(String subject);

  default void clearCurrentCartForSubject(String subject, CartId cartId) {
  }
}
