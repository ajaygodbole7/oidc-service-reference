package com.example.commerce.catalog.domain;

public record Sku(String value) {
  public static final int MAX_LENGTH = 255;

  public Sku {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException("sku is required");
    }
    if (value.length() > MAX_LENGTH) {
      throw new IllegalArgumentException("sku must be at most " + MAX_LENGTH + " characters");
    }
  }
}
