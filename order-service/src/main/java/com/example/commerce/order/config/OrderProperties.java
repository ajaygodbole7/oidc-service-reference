package com.example.commerce.order.config;

import com.example.commerce.security.CommerceJwtValidator;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Typed configuration for order-service, replacing the scattered {@code @Value} lookups in
 * {@link OrderConfig}. Validation fails the context at boot if a required value is missing, so a
 * misconfigured deploy never starts serving instead of failing the first request.
 *
 * <p>Order-service's configuration is exactly its OIDC token-validation settings and its
 * service-to-service payment client (datasource plus payment client secret). Order ownership is
 * intrinsic (an owner-identity check in the application service) and checkout resolves the caller's
 * own cart by subject, so no external resource-authorization client is configured here. The
 * preshared-key fail-closed teaching lives in catalog-service.
 */
@ConfigurationProperties("order")
@Validated
public class OrderProperties {

  @Valid
  private final Oidc oidc = new Oidc();

  @Valid
  private final Payment payment = new Payment();

  @Valid
  private final Cart cart = new Cart();

  public Oidc getOidc() {
    return oidc;
  }

  public Payment getPayment() {
    return payment;
  }

  public Cart getCart() {
    return cart;
  }

  /** Token-validation settings for the edge JWT filter. */
  public static class Oidc {

    @NotBlank
    private String issuerUri = "";

    @NotBlank
    private String audience = "commerce-api";

    @NotNull
    private URI jwksUri = URI.create("about:blank");

    @NotBlank
    private String rolesClaimPath = CommerceJwtValidator.DEFAULT_ROLES_CLAIM_PATH;

    /** Clients allowed to have obtained a user token (azp, else client_id): the BFF only. */
    @NotEmpty
    private Set<String> allowedClients = Set.of(CommerceJwtValidator.DEFAULT_ALLOWED_CLIENT);

    public Set<String> getAllowedClients() {
      return allowedClients;
    }

    public void setAllowedClients(Set<String> allowedClients) {
      this.allowedClients = allowedClients;
    }

    public String getIssuerUri() {
      return issuerUri;
    }

    public void setIssuerUri(String issuerUri) {
      this.issuerUri = issuerUri;
    }

    public String getAudience() {
      return audience;
    }

    public void setAudience(String audience) {
      this.audience = audience;
    }

    public URI getJwksUri() {
      return jwksUri;
    }

    public void setJwksUri(URI jwksUri) {
      this.jwksUri = jwksUri;
    }

    public String getRolesClaimPath() {
      return rolesClaimPath;
    }

    public void setRolesClaimPath(String rolesClaimPath) {
      this.rolesClaimPath = rolesClaimPath;
    }
  }

  /** Service-to-service cart snapshot client settings. */
  public static class Cart {

    @NotBlank
    private String snapshotUri = "http://localhost:8083/internal/carts/by-subject/{subject}";

    @NotBlank
    private String clearUri = "http://localhost:8083/internal/carts/by-subject/{subject}/items?cartId={cartId}";

    @NotBlank
    private String tokenUri = "";

    @NotBlank
    private String clientId = "order-service";

    @NotBlank
    private String clientSecret = "";

    @NotNull
    private Duration connectTimeout = Duration.ofSeconds(3);

    @NotNull
    private Duration readTimeout = Duration.ofSeconds(5);

    public String getSnapshotUri() {
      return snapshotUri;
    }

    public void setSnapshotUri(String snapshotUri) {
      this.snapshotUri = snapshotUri;
    }

    public String getClearUri() {
      return clearUri;
    }

    public void setClearUri(String clearUri) {
      this.clearUri = clearUri;
    }

    public String getTokenUri() {
      return tokenUri;
    }

    public void setTokenUri(String tokenUri) {
      this.tokenUri = tokenUri;
    }

    public String getClientId() {
      return clientId;
    }

    public void setClientId(String clientId) {
      this.clientId = clientId;
    }

    public String getClientSecret() {
      return clientSecret;
    }

    public void setClientSecret(String clientSecret) {
      this.clientSecret = clientSecret;
    }

    public Duration getConnectTimeout() {
      return connectTimeout;
    }

    public void setConnectTimeout(Duration connectTimeout) {
      this.connectTimeout = connectTimeout;
    }

    public Duration getReadTimeout() {
      return readTimeout;
    }

    public void setReadTimeout(Duration readTimeout) {
      this.readTimeout = readTimeout;
    }
  }

  /** Service-to-service payment client settings: endpoints, transport timeouts, and retry budget. */
  public static class Payment {

    @NotBlank
    private String authorizeUri = "";

    @NotBlank
    private String tokenUri = "";

    @NotBlank
    private String clientId = "order-service";

    @NotBlank
    private String clientSecret = "";

    /** TCP connect timeout for token + authorize calls. A hung Keycloak/payment must not pin a thread. */
    @NotNull
    private Duration connectTimeout = Duration.ofSeconds(3);

    /** Socket read timeout for token + authorize calls. */
    @NotNull
    private Duration readTimeout = Duration.ofSeconds(5);

    /** Total attempts (1 = no retry) for a TRANSIENT failure only; declines and 4xx are never retried. */
    @Min(1)
    private int maxAttempts = 3;

    /** Base backoff between transient retries; jittered up to 2x in the client. */
    @NotNull
    private Duration retryBackoff = Duration.ofMillis(200);

    public String getAuthorizeUri() {
      return authorizeUri;
    }

    public void setAuthorizeUri(String authorizeUri) {
      this.authorizeUri = authorizeUri;
    }

    public String getTokenUri() {
      return tokenUri;
    }

    public void setTokenUri(String tokenUri) {
      this.tokenUri = tokenUri;
    }

    public String getClientId() {
      return clientId;
    }

    public void setClientId(String clientId) {
      this.clientId = clientId;
    }

    public String getClientSecret() {
      return clientSecret;
    }

    public void setClientSecret(String clientSecret) {
      this.clientSecret = clientSecret;
    }

    public Duration getConnectTimeout() {
      return connectTimeout;
    }

    public void setConnectTimeout(Duration connectTimeout) {
      this.connectTimeout = connectTimeout;
    }

    public Duration getReadTimeout() {
      return readTimeout;
    }

    public void setReadTimeout(Duration readTimeout) {
      this.readTimeout = readTimeout;
    }

    public int getMaxAttempts() {
      return maxAttempts;
    }

    public void setMaxAttempts(int maxAttempts) {
      this.maxAttempts = maxAttempts;
    }

    public Duration getRetryBackoff() {
      return retryBackoff;
    }

    public void setRetryBackoff(Duration retryBackoff) {
      this.retryBackoff = retryBackoff;
    }
  }
}
