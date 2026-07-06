package com.example.commerce.order.integration;

import com.example.commerce.order.domain.CartId;
import com.example.commerce.order.domain.Money;
import com.example.commerce.order.domain.OrderLine;
import com.example.commerce.order.domain.ProductId;
import com.example.commerce.order.service.CartLookup;
import com.example.commerce.order.service.CartSnapshot;
import com.example.commerce.web.error.ServiceUnavailableException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Service-to-service cart snapshot lookup for checkout. Order-service proves itself with its
 * client-credentials token; the subject remains command data, not caller authentication.
 */
public final class HttpCartLookup implements CartLookup {

  private static final Logger log = LoggerFactory.getLogger(HttpCartLookup.class);
  private static final String TOKEN_SCOPE = "cart.audience carts:read carts:write";

  private final RestClient http;
  private final String snapshotUri;
  private final String clearUri;
  private final String tokenUri;
  private final String clientId;
  private final String clientSecret;

  public HttpCartLookup(
      RestClient http,
      String snapshotUri,
      String clearUri,
      String tokenUri,
      String clientId,
      String clientSecret) {
    this.http = http;
    this.snapshotUri = snapshotUri;
    this.clearUri = clearUri;
    this.tokenUri = tokenUri;
    this.clientId = clientId;
    this.clientSecret = clientSecret;
  }

  @Override
  public Optional<CartSnapshot> findCurrentCartForSubject(String subject) {
    String token = fetchServiceToken();
    CartSnapshotResponse response;
    try {
      response = http.get()
          .uri(snapshotUri, subject)
          .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
          .retrieve()
          .body(CartSnapshotResponse.class);
    } catch (RestClientResponseException statusError) {
      if (statusError.getStatusCode().value() == 404) {
        return Optional.empty();
      }
      throw unavailable(statusError);
    } catch (RestClientException transportError) {
      throw unavailable(transportError);
    }
    if (response == null) {
      return Optional.empty();
    }
    if (response.id() == null || response.id().isBlank() || response.lines() == null) {
      throw new ServiceUnavailableException("cart-unavailable", "cart snapshot returned invalid data");
    }
    return Optional.of(new CartSnapshot(new CartId(response.id()), response.lines().stream()
        .map(HttpCartLookup::toOrderLine)
        .toList()));
  }

  // Best-effort, post-commit cart clear (see CartLookup contract). By the time checkout calls this
  // the order is already durable and payment is authorized, so a clear failure must NOT surface as a
  // request failure — that would report a committed, charged order as failed. A 404 is a benign
  // no-op (the cart was already cleared, or the caller has since started a new cart with a different
  // id); any other outage is logged and swallowed. The cart is authoritative-by-subject and
  // self-corrects: the next checkout re-reads and re-clears it.
  @Override
  public void clearCurrentCartForSubject(String subject, CartId cartId) {
    String token;
    try {
      token = fetchServiceToken();
    } catch (ServiceUnavailableException tokenError) {
      log.warn("cart clear skipped: could not obtain service token (order already committed)");
      return;
    }
    try {
      http.delete()
          .uri(clearUri, subject, cartId.value())
          .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
          .retrieve()
          .toBodilessEntity();
    } catch (RestClientResponseException statusError) {
      if (statusError.getStatusCode().value() != 404) {
        log.warn("cart clear failed with status {} (order already committed; cart self-corrects)",
            statusError.getStatusCode().value());
      }
    } catch (RestClientException clearError) {
      log.warn("cart clear failed with a transport error (order already committed; cart self-corrects)");
    }
  }

  private String fetchServiceToken() {
    MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
    form.add("grant_type", "client_credentials");
    form.add("client_id", clientId);
    form.add("client_secret", clientSecret);
    form.add("scope", TOKEN_SCOPE);
    Map<?, ?> body;
    try {
      body = http.post()
          .uri(tokenUri)
          .contentType(MediaType.APPLICATION_FORM_URLENCODED)
          .body(form)
          .retrieve()
          .body(Map.class);
    } catch (RestClientException tokenError) {
      throw unavailable(tokenError);
    }
    Object accessToken = body == null ? null : body.get("access_token");
    if (!(accessToken instanceof String token) || token.isBlank()) {
      throw new ServiceUnavailableException("cart-unavailable", "cart service token response had no access_token");
    }
    return token;
  }

  private static OrderLine toOrderLine(Line line) {
    if (line.productId() == null || line.productId().isBlank()
        || line.quantity() == null || line.quantity() < 1
        || line.unitPriceCents() == null || line.unitPriceCents() < 0
        || line.currency() == null || line.currency().isBlank()) {
      throw new ServiceUnavailableException("cart-unavailable", "cart snapshot returned invalid line data");
    }
    return new OrderLine(
        new ProductId(line.productId()),
        line.quantity(),
        new Money(BigDecimal.valueOf(line.unitPriceCents()).movePointLeft(2), line.currency()));
  }

  private static ServiceUnavailableException unavailable(Throwable cause) {
    return new ServiceUnavailableException("cart-unavailable", "cart service is unavailable", cause);
  }

  record CartSnapshotResponse(@Nullable String id, @Nullable List<Line> lines) {
  }

  record Line(
      @Nullable String productId,
      @Nullable Integer quantity,
      @Nullable Long unitPriceCents,
      @Nullable String currency) {
  }
}
