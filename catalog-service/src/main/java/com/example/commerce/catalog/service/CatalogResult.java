package com.example.commerce.catalog.service;

import com.example.commerce.catalog.domain.Product;
import com.example.commerce.security.DecisionTrace;

public record CatalogResult(Product product, DecisionTrace trace) {
}
