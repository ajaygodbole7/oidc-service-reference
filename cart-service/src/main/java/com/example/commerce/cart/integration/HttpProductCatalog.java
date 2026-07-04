package com.example.commerce.cart.integration;

import com.example.commerce.cart.domain.Money;
import com.example.commerce.cart.domain.ProductId;
import com.example.commerce.cart.service.ProductCatalog;
import com.example.commerce.web.error.ServiceUnavailableException;
import java.math.BigDecimal;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Reads the authoritative unit price from catalog-service's public product endpoint
 * ({@code GET /api/catalog/products/{productId}}). Catalog reads are anonymous, so this is a plain
 * internal service-to-service GET — no bearer needed.
 *
 * <p>A missing product (404) is an empty result the application service maps to 422; any other
 * transport/status failure is surfaced as {@link ServiceUnavailableException} (503) so add-to-cart
 * fails closed rather than falling back to a caller-supplied or zero price.
 */
public final class HttpProductCatalog implements ProductCatalog {

  private final RestClient restClient;
  private final String baseUrl;

  public HttpProductCatalog(RestClient restClient, String baseUrl) {
    this.restClient = restClient;
    this.baseUrl = baseUrl;
  }

  @Override
  public Optional<Money> priceOf(ProductId productId) {
    try {
      CatalogProductResponse product = restClient.get()
          .uri(baseUrl + "/api/catalog/products/{productId}", productId.value())
          .retrieve()
          .body(CatalogProductResponse.class);
      if (product == null) {
        return Optional.empty();
      }
      if (product.currency() == null || product.currency().isBlank()
          || product.priceCents() == null || product.priceCents() < 0) {
        throw new ServiceUnavailableException("catalog-unavailable", "product catalog returned invalid price data");
      }
      BigDecimal amount = BigDecimal.valueOf(product.priceCents()).movePointLeft(2);
      return Optional.of(new Money(amount, product.currency()));
    } catch (RestClientResponseException statusError) {
      if (statusError.getStatusCode().value() == 404) {
        return Optional.empty();
      }
      throw new ServiceUnavailableException("catalog-unavailable", "product catalog is unavailable");
    } catch (RestClientException transportError) {
      throw new ServiceUnavailableException("catalog-unavailable", "product catalog is unavailable");
    }
  }

  /** The subset of catalog-service's ProductResponse the cart needs: the authoritative price. */
  record CatalogProductResponse(
      @Nullable String id,
      @Nullable String sku,
      @Nullable String name,
      @Nullable String currency,
      @Nullable Long priceCents,
      @Nullable String inventoryStatus) {
  }
}
