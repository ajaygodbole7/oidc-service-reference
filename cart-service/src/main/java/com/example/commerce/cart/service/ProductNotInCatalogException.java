package com.example.commerce.cart.service;

import com.example.commerce.web.error.BusinessRuleException;

/**
 * Raised when a caller tries to add a product that the catalog does not carry. Extends the starter's
 * {@link BusinessRuleException} so the auto-configured RFC 9457 advice maps it to HTTP 422 with
 * {@code errorCode = PRODUCT_NOT_IN_CATALOG}; no per-service handler code.
 */
public final class ProductNotInCatalogException extends BusinessRuleException {

  public ProductNotInCatalogException(String message) {
    super("product-not-in-catalog", message);
  }
}
