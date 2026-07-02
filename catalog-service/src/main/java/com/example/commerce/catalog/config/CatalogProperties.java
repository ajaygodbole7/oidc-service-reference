package com.example.commerce.catalog.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Typed catalog configuration, replacing the scattered {@code @Value} lookups in {@link CatalogConfig}.
 * Bean-Validation-checked at startup so a missing issuer or JWKS URI fails fast with a clear message
 * instead of surfacing as a null deep in the JWT validator. Defaults live here in Java; the deployment
 * overrides only what differs.
 */
@ConfigurationProperties("catalog")
@Validated
public class CatalogProperties {

  @Valid
  private final Oidc oidc;

  public CatalogProperties(Oidc oidc) {
    this.oidc = oidc;
  }

  public Oidc getOidc() {
    return oidc;
  }

  /** OIDC settings for validating incoming user access tokens (aud = commerce-api). */
  public record Oidc(
      @NotBlank String issuerUri,
      @NotBlank String audience,
      @NotNull URI jwksUri) {

    public Oidc {
      if (audience == null || audience.isBlank()) {
        audience = "commerce-api";
      }
    }
  }
}
