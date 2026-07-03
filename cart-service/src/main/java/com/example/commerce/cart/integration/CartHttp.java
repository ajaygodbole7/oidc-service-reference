package com.example.commerce.cart.integration;

import java.time.Duration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Builds the cart-service service-to-service {@link RestClient} with finite transport timeouts.
 *
 * <p>A bare {@code RestClient.create()} inherits infinite connect/read timeouts, so a hung
 * catalog-service would pin the add-to-cart request thread indefinitely; under load that drains the
 * request pool from one stalled downstream. Mirrors order-service's {@code OrderHttp}: the timeouts
 * are configuration knobs (see {@code CartProperties.Catalog}), not constants.
 */
public final class CartHttp {

  private CartHttp() {
  }

  public static RestClient catalogClient(Duration connectTimeout, Duration readTimeout) {
    SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(connectTimeout);
    factory.setReadTimeout(readTimeout);
    return RestClient.builder().requestFactory(factory).build();
  }
}
