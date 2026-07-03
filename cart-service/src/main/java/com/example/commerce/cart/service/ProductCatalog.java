package com.example.commerce.cart.service;

import com.example.commerce.cart.domain.Money;
import com.example.commerce.cart.domain.ProductId;
import java.util.Optional;

/**
 * Resolves the authoritative unit price for a product from the catalog.
 *
 * <p>Price is a server-derived fact: the browser supplies only a product id and quantity when
 * adding to the cart, never the price. The application service resolves the price here so a caller
 * cannot dictate what they pay. An empty result means the catalog has no such product.
 */
public interface ProductCatalog {

  Optional<Money> priceOf(ProductId productId);
}
