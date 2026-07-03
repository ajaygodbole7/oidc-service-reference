package com.example.commerce.cart.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Typed model for the {@code cart.*} cluster, replacing the {@code @Value} reads in
 * {@link CartConfig}. Bean-validation runs at boot, so a missing required value fails fast.
 *
 * <p>Cart authorizes ownership as intrinsic data (owner-identity on {@code owner_sub}). It binds the
 * OIDC validation inputs and the catalog client used to resolve authoritative product prices at
 * add-to-cart time. Non-secret values keep dev-friendly defaults via {@link DefaultValue}.
 */
@Validated
@ConfigurationProperties(prefix = "cart")
public record CartProperties(
    @Valid @NotNull Oidc oidc,
    @Valid @NotNull @DefaultValue Catalog catalog) {

  /** OIDC validation inputs for {@code CommerceJwtValidator}. */
  public record Oidc(
      @NotNull URI issuerUri,
      @NotBlank @DefaultValue("commerce-api") String audience,
      @NotNull URI jwksUri) {
  }

  /**
   * Catalog client settings: the base URL of catalog-service (its public product read endpoint) and
   * finite transport timeouts so a hung catalog cannot pin the add-to-cart thread.
   */
  public record Catalog(
      @NotBlank @DefaultValue("http://localhost:8084") String baseUrl,
      @NotNull @DefaultValue("3s") Duration connectTimeout,
      @NotNull @DefaultValue("5s") Duration readTimeout) {
  }
}
