package com.example.commerce.cart.service;

import com.example.commerce.cart.domain.ProductId;
import com.example.commerce.cart.domain.Quantity;

/**
 * Add-to-cart input. Carries only the product id and quantity — the unit price is a server-derived
 * fact resolved from the {@link ProductCatalog}, never supplied by the caller.
 */
public record AddItemCommand(ProductId productId, Quantity quantity) {
}
