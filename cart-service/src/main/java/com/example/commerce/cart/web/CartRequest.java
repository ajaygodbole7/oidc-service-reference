package com.example.commerce.cart.web;

import com.example.commerce.cart.domain.Quantity;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

public final class CartRequest {

  private CartRequest() {
  }

  /**
   * Add-to-cart body: product id and quantity only. The unit price is resolved server-side from the
   * catalog, so it is deliberately NOT a request field — a caller cannot choose what it pays.
   */
  public record AddItem(
      @NotBlank String productId,
      @Min(1) @Max(Quantity.MAX) int quantity) {

    Quantity quantityValue() {
      return new Quantity(quantity);
    }
  }
}
