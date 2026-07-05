package com.example.commerce.catalog.domain;

public record ProductName(String value) {
  public static final int MAX_LENGTH = 255;

  public ProductName {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException("product name is required");
    }
    if (value.length() > MAX_LENGTH) {
      throw new IllegalArgumentException("product name must be at most " + MAX_LENGTH + " characters");
    }
  }
}
