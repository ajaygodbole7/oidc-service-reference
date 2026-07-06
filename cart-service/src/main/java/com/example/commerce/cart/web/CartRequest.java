package com.example.commerce.cart.web;

import com.example.commerce.cart.domain.Quantity;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public final class CartRequest {

  private CartRequest() {
  }

  /**
   * Add-to-cart body: product id and quantity only. The unit price is resolved server-side from the
   * catalog, so it is deliberately NOT a request field — a caller cannot choose what it pays.
   */
  public record AddItem(
      // Length-capped at the edge so an oversized id is a clean 400 before it reaches the service;
      // the service additionally bounds CR/LF and length when echoing an unknown id (see
      // CartApplicationService#bounded). A product id is a 13-char TSID, so 64 is generous.
      @NotBlank @Size(max = 64) String productId,
      @Min(1) @Max(Quantity.MAX) int quantity) {

    Quantity quantityValue() {
      return new Quantity(quantity);
    }
  }
}
