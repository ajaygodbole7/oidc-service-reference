package com.example.commerce.cart.domain;

public record Quantity(int value) {
  public static final int MAX = 999;

  public Quantity {
    if (value <= 0) {
      throw new IllegalArgumentException("quantity must be positive");
    }
    if (value > MAX) {
      throw new IllegalArgumentException("quantity must be at most " + MAX);
    }
  }

  public Quantity plus(Quantity other) {
    return new Quantity(Math.addExact(value, other.value));
  }
}
