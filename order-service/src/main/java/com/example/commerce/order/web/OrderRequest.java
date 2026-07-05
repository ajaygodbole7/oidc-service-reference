package com.example.commerce.order.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public final class OrderRequest {

  private OrderRequest() {
  }

  public record Checkout(
      @NotBlank @Size(max = 128) String paymentMethodId,
      @NotBlank @Size(max = 32) String shippingPostalCode) {
  }
}
