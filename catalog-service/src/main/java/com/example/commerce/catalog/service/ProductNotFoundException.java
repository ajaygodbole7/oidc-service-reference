package com.example.commerce.catalog.service;

import com.example.commerce.catalog.domain.ProductId;
import com.example.commerce.web.error.ResourceNotFoundException;

/**
 * Thrown when no product matches the requested id. Extends the shared {@link ResourceNotFoundException}
 * base so the starter's single {@code GlobalExceptionHandler} maps it to a 404 RFC 9457 problem with
 * {@code type=<base-url>/product-not-found} and {@code errorCode=PRODUCT_NOT_FOUND}.
 */
public final class ProductNotFoundException extends ResourceNotFoundException {

  public ProductNotFoundException(ProductId id) {
    super("product-not-found", "no product with id " + bounded(id.value()));
  }

  // The id is a caller-supplied path variable, echoed into the problem+json detail and logs.
  // Strip CR/LF and cap the length so a hostile id cannot forge log lines or reflect unbounded
  // input (mirrors the bounded-evidence rule applied to JWT failures in CommercePrincipalFilter).
  private static String bounded(String id) {
    String sanitized = id.replaceAll("[\\r\\n]+", " ");
    return sanitized.length() > 32 ? sanitized.substring(0, 32) + "..." : sanitized;
  }
}
