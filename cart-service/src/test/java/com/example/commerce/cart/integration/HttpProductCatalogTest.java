package com.example.commerce.cart.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.example.commerce.cart.domain.Money;
import com.example.commerce.cart.domain.ProductId;
import com.example.commerce.web.error.ServiceUnavailableException;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class HttpProductCatalogTest {

  @Test
  void resolves_authoritative_price_from_catalog_response() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    server.expect(requestTo("http://catalog/api/catalog/products/sku-1"))
        .andRespond(withSuccess("""
            {
              "id": "sku-1",
              "name": "Starter Mug",
              "currency": "USD",
              "priceCents": 1250,
              "inventoryStatus": "IN_STOCK"
            }
            """, MediaType.APPLICATION_JSON));
    HttpProductCatalog catalog = new HttpProductCatalog(builder.build(), "http://catalog");

    Optional<Money> price = catalog.priceOf(new ProductId("sku-1"));

    assertThat(price).contains(Money.usd("12.50"));
    server.verify();
  }

  @Test
  void missing_price_fails_closed_instead_of_defaulting_to_zero() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    server.expect(requestTo("http://catalog/api/catalog/products/sku-1"))
        .andRespond(withSuccess("""
            {
              "id": "sku-1",
              "name": "Starter Mug",
              "currency": "USD",
              "inventoryStatus": "IN_STOCK"
            }
            """, MediaType.APPLICATION_JSON));
    HttpProductCatalog catalog = new HttpProductCatalog(builder.build(), "http://catalog");

    assertThatThrownBy(() -> catalog.priceOf(new ProductId("sku-1")))
        .isInstanceOf(ServiceUnavailableException.class)
        .hasMessageContaining("invalid price data");
    server.verify();
  }
}
