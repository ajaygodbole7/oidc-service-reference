package com.example.commerce.order.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.example.commerce.order.domain.CartId;
import com.example.commerce.order.domain.Money;
import com.example.commerce.web.error.ServiceUnavailableException;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class HttpCartLookupTest {

  @Test
  void fetches_cart_snapshot_using_service_token() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    server.expect(requestTo("http://keycloak/token"))
        .andExpect(content().string(Matchers.containsString("grant_type=client_credentials")))
        .andExpect(content().string(Matchers.containsString("client_id=order-service")))
        .andExpect(content().string(Matchers.containsString("scope=cart.audience+carts%3Aread+carts%3Awrite")))
        .andRespond(withSuccess("{\"access_token\":\"service-token\"}", MediaType.APPLICATION_JSON));
    server.expect(requestTo("http://cart/internal/carts/by-subject/alice"))
        .andExpect(header("Authorization", "Bearer service-token"))
        .andRespond(withSuccess("""
            {
              "id": "alice-cart",
              "lines": [
                {
                  "productId": "6801HWW000000",
                  "quantity": 2,
                  "unitPriceCents": 1250,
                  "currency": "USD"
                }
              ]
            }
            """, MediaType.APPLICATION_JSON));
    HttpCartLookup lookup = new HttpCartLookup(
        builder.build(),
        "http://cart/internal/carts/by-subject/{subject}",
        "http://cart/internal/carts/by-subject/{subject}/items?cartId={cartId}",
        "http://keycloak/token",
        "order-service",
        "secret");

    var snapshot = lookup.findCurrentCartForSubject("alice");

    assertThat(snapshot).isPresent();
    assertThat(snapshot.orElseThrow().id()).isEqualTo(new CartId("alice-cart"));
    assertThat(snapshot.orElseThrow().lines()).singleElement()
        .satisfies(line -> {
          assertThat(line.quantity()).isEqualTo(2);
          assertThat(line.unitPrice()).isEqualTo(Money.usd("12.50"));
        });
    server.verify();
  }

  @Test
  void malformed_snapshot_price_fails_closed() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    server.expect(requestTo("http://keycloak/token"))
        .andExpect(content().string(Matchers.containsString("scope=cart.audience+carts%3Aread+carts%3Awrite")))
        .andRespond(withSuccess("{\"access_token\":\"service-token\"}", MediaType.APPLICATION_JSON));
    server.expect(requestTo("http://cart/internal/carts/by-subject/alice"))
        .andRespond(withSuccess("""
            {
              "id": "alice-cart",
              "lines": [
                { "productId": "6801HWW000000", "quantity": 2, "currency": "USD" }
              ]
            }
            """, MediaType.APPLICATION_JSON));
    HttpCartLookup lookup = new HttpCartLookup(
        builder.build(),
        "http://cart/internal/carts/by-subject/{subject}",
        "http://cart/internal/carts/by-subject/{subject}/items?cartId={cartId}",
        "http://keycloak/token",
        "order-service",
        "secret");

    assertThatThrownBy(() -> lookup.findCurrentCartForSubject("alice"))
        .isInstanceOf(ServiceUnavailableException.class)
        .hasMessageContaining("invalid line data");
    server.verify();
  }

  @Test
  void clears_consumed_cart_using_service_token() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    server.expect(requestTo("http://keycloak/token"))
        .andExpect(content().string(Matchers.containsString("scope=cart.audience+carts%3Aread+carts%3Awrite")))
        .andRespond(withSuccess("{\"access_token\":\"service-token\"}", MediaType.APPLICATION_JSON));
    server.expect(requestTo("http://cart/internal/carts/by-subject/alice/items?cartId=alice-cart"))
        .andExpect(header("Authorization", "Bearer service-token"))
        .andRespond(withNoContent());
    HttpCartLookup lookup = new HttpCartLookup(
        builder.build(),
        "http://cart/internal/carts/by-subject/{subject}",
        "http://cart/internal/carts/by-subject/{subject}/items?cartId={cartId}",
        "http://keycloak/token",
        "order-service",
        "secret");

    lookup.clearCurrentCartForSubject("alice", new CartId("alice-cart"));

    server.verify();
  }

  @Test
  void clear_is_best_effort_a_404_does_not_throw() {
    // The order is already committed and charged by the time clear runs; a 404 (cart already
    // cleared, or the caller has since started a new cart with a different id) must be a benign
    // no-op, never a request failure.
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    server.expect(requestTo("http://keycloak/token"))
        .andRespond(withSuccess("{\"access_token\":\"service-token\"}", MediaType.APPLICATION_JSON));
    server.expect(requestTo("http://cart/internal/carts/by-subject/alice/items?cartId=stale-cart"))
        .andRespond(withStatus(org.springframework.http.HttpStatus.NOT_FOUND));
    HttpCartLookup lookup = new HttpCartLookup(
        builder.build(),
        "http://cart/internal/carts/by-subject/{subject}",
        "http://cart/internal/carts/by-subject/{subject}/items?cartId={cartId}",
        "http://keycloak/token",
        "order-service",
        "secret");

    assertThatCode(() -> lookup.clearCurrentCartForSubject("alice", new CartId("stale-cart")))
        .doesNotThrowAnyException();
    server.verify();
  }

  @Test
  void clear_is_best_effort_a_server_error_does_not_throw() {
    // A transient cart-service outage at the clear step must not fail an already-committed order.
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    server.expect(requestTo("http://keycloak/token"))
        .andRespond(withSuccess("{\"access_token\":\"service-token\"}", MediaType.APPLICATION_JSON));
    server.expect(requestTo("http://cart/internal/carts/by-subject/alice/items?cartId=alice-cart"))
        .andRespond(withServerError());
    HttpCartLookup lookup = new HttpCartLookup(
        builder.build(),
        "http://cart/internal/carts/by-subject/{subject}",
        "http://cart/internal/carts/by-subject/{subject}/items?cartId={cartId}",
        "http://keycloak/token",
        "order-service",
        "secret");

    assertThatCode(() -> lookup.clearCurrentCartForSubject("alice", new CartId("alice-cart")))
        .doesNotThrowAnyException();
    server.verify();
  }
}
