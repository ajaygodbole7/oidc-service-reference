package com.example.commerce.cart.config;

import com.example.commerce.security.SecretSentinel;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Boot-time fail-closed guard against shipping a committed dev secret to a non-local profile.
 * cart-service seeds a dev default for its datasource password so the stack is zero-config
 * locally; that default carries the marker {@value SecretSentinel#MARKER} (shared via
 * {@link SecretSentinel}). The datasource password is the only sentinel secret to guard here.
 *
 * <p>The guard fails closed: any secret still holding the sentinel aborts boot under
 * <em>any</em> profile that is not an explicit local-dev profile (local/dev/test) — including
 * when no profile is active at all, so a copied artifact that forgets to set a profile cannot
 * ship a dev sentinel with only a WARN. Only an explicit local profile downgrades to a WARN.
 * The check runs at bean initialization ({@link PostConstruct}) so it aborts before the
 * embedded web server begins accepting traffic — not after, the way an ApplicationReadyEvent
 * listener would. This mirrors auth-service's SecretSentinelValidator for the domain tier.
 *
 * <p>The same guard also rejects a non-https JWKS URI outside a local profile: the signing-key
 * endpoint {@code CommerceJwtValidator} polls must not be fetched over http in a real deployment
 * (a MITM there forges tokens). Local profiles keep http (the compose network's
 * {@code http://keycloak:8080}).
 */
@Component
class SecretSentinelGuard {
  private static final Logger log = LoggerFactory.getLogger(SecretSentinelGuard.class);

  private final Environment env;

  SecretSentinelGuard(Environment env) {
    this.env = env;
  }

  @PostConstruct
  void validateOnStartup() {
    // Fail-closed: outside a local profile every JWKS URI the validators fetch signing keys from
    // must be https — an http URI is a MITM vector for forged tokens. cart validates USER tokens
    // (cart.oidc.jwks-uri) and S2S tokens (cart.internal.jwks-uri), so both are guarded. Local dev
    // fetches from http://keycloak:8080 over the compose network, so http stays allowed locally.
    if (!SecretSentinel.isLocalProfile(env.getActiveProfiles())) {
      requireHttpsJwks("cart.oidc.jwks-uri", "CART_OIDC_JWKS_URI");
      requireHttpsJwks("cart.internal.jwks-uri", "CART_INTERNAL_JWKS_URI");
    }

    String datasourcePassword = env.getProperty("spring.datasource.password");

    if (!SecretSentinel.containsSentinel(datasourcePassword)) {
      return;
    }

    if (!SecretSentinel.isLocalProfile(env.getActiveProfiles())) {
      // Fail-closed: only an explicit local-dev profile may run with dev secrets. The
      // exception aborts bean initialization, so the web server never starts and
      // SpringApplication.run() exits non-zero.
      throw new IllegalStateException(
          "Refusing to run with default dev secrets outside a local profile. "
              + "Set CART_DATASOURCE_PASSWORD explicitly.");
    }

    log.warn("CART_DATASOURCE_PASSWORD is the local-dev sentinel — replace before any non-local deploy.");
  }

  private void requireHttpsJwks(String property, String envVar) {
    String jwksUri = env.getProperty(property);
    if (jwksUri != null && !jwksUri.regionMatches(true, 0, "https://", 0, 8)) {
      throw new IllegalStateException(
          "Refusing to fetch JWKS over a non-https URI outside a local profile. Set "
              + envVar + " to an https URL.");
    }
  }
}
