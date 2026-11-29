package com.example.commerce.catalog.config;

import com.example.commerce.security.CommerceJwtValidator;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.util.Set;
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

  /**
   * OIDC settings for validating incoming user access tokens (aud = commerce-api).
   *
   * <p>{@code rolesClaimPath} is the provider-agnostic knob: it names the (dotted) claim path
   * where the IdP puts the caller's roles/groups so a group-conferred capability (a merchant's
   * {@code catalog:write}, delivered as Keycloak group -> realm role -> {@code realm_access.roles})
   * satisfies the gate-3 scope check with no catalog code change. Keycloak: {@code realm_access.roles};
   * Entra ID: {@code roles} or {@code groups}; Okta: {@code groups}; Cognito: {@code cognito:groups};
   * Auth0: a namespaced claim. Defaults to Keycloak's path; a blank value disables the roles source
   * (scopes only), which is fail-safe, not fail-open.
   */
  public record Oidc(
      @NotBlank String issuerUri,
      @NotBlank String audience,
      @NotNull URI jwksUri,
      String rolesClaimPath,
      // Clients allowed to have obtained a user token (azp, else client_id): the BFF only.
      Set<String> allowedClients) {

    public Oidc {
      if (audience == null || audience.isBlank()) {
        audience = "commerce-api";
      }
      if (rolesClaimPath == null || rolesClaimPath.isBlank()) {
        rolesClaimPath = CommerceJwtValidator.DEFAULT_ROLES_CLAIM_PATH;
      }
      allowedClients = allowedClients == null || allowedClients.isEmpty()
          ? Set.of(CommerceJwtValidator.DEFAULT_ALLOWED_CLIENT)
          : Set.copyOf(allowedClients);
    }
  }
}
