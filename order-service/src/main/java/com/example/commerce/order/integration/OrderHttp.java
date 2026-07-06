package com.example.commerce.order.integration;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.time.Duration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Builds the order-service service-to-service {@link RestClient} with finite transport timeouts.
 *
 * <p>A bare {@code RestClient.create()} inherits infinite connect/read timeouts, so a hung Keycloak
 * (token endpoint) or payment-service would pin the checkout request thread indefinitely; under load
 * that drains the request pool from one stalled downstream. Mirrors auth-service's {@code IdpHttp}:
 * the timeouts are configuration knobs (see {@code OrderProperties.Payment}), not constants. A read
 * timeout surfaces as a {@code ResourceAccessException}, which {@link HttpPaymentClient} classifies
 * as a {@link TransientPaymentException}.
 */
public final class OrderHttp {

  private OrderHttp() {
  }

  public static RestClient paymentClient(Duration connectTimeout, Duration readTimeout) {
    return client(connectTimeout, readTimeout);
  }

  public static RestClient cartClient(Duration connectTimeout, Duration readTimeout) {
    return client(connectTimeout, readTimeout);
  }

  private static RestClient client(Duration connectTimeout, Duration readTimeout) {
    // Never follow redirects on S2S calls: the authorize GET carries Authorization: Bearer
    // <service-token> and the token POST carries client_secret, so a hijacked/hostile upstream 302
    // must not be allowed to re-send the credential to an attacker-controlled host.
    // SimpleClientHttpRequestFactory exposes no redirect switch, so disable it on the underlying
    // HttpURLConnection via the prepareConnection hook.
    SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory() {
      @Override
      protected void prepareConnection(HttpURLConnection connection, String httpMethod)
          throws IOException {
        super.prepareConnection(connection, httpMethod);
        connection.setInstanceFollowRedirects(false);
      }
    };
    factory.setConnectTimeout(connectTimeout);
    factory.setReadTimeout(readTimeout);
    return RestClient.builder().requestFactory(factory).build();
  }
}
