package com.example.commerce.cart.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Typed model for the {@code cart.*} cluster, replacing the {@code @Value} reads in
 * {@link CartConfig}. Bean-validation runs at boot, so a missing required value fails fast.
 *
 * <p>Cart authorizes ownership as intrinsic data (owner-identity on {@code owner_sub}); it does not
 * call SpiceDB, so there is no SpiceDB config here. The preshared-key fail-closed teaching lives in
 * catalog-service, the one service that is genuinely relational. Non-secret values keep dev-friendly
 * defaults via {@link DefaultValue}.
 */
@Validated
@ConfigurationProperties(prefix = "cart")
public record CartProperties(@Valid @NotNull Oidc oidc) {

  /** OIDC validation inputs for {@code CommerceJwtValidator}. */
  public record Oidc(
      @NotNull URI issuerUri,
      @NotBlank @DefaultValue("commerce-api") String audience,
      @NotNull URI jwksUri) {
  }
}
