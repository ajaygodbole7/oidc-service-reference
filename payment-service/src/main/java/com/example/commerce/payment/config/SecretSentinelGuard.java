package com.example.commerce.payment.config;

import com.example.commerce.security.SecretSentinel;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Boot-time fail-closed guard against shipping a committed dev secret to a non-local profile.
 * payment-service seeds a dev default for its datasource password so the stack is zero-config
 * locally; the default carries the marker {@value SecretSentinel#MARKER} (shared via
 * {@link SecretSentinel}). payment-service authorizes the calling service via its JWT, so the
 * datasource password is its only sentinel secret.
 *
 * <p>The guard fails closed: the secret still holding the sentinel aborts boot under
 * <em>any</em> profile that is not an explicit local-dev profile (local/dev/test) — including
 * when no profile is active at all, so a copied artifact that forgets to set a profile cannot
 * ship a dev sentinel with only a WARN. Only an explicit local profile downgrades to a WARN.
 * The check runs at bean initialization ({@link PostConstruct}) so it aborts before the
 * embedded web server begins accepting traffic — not after, the way an ApplicationReadyEvent
 * listener would. This mirrors auth-service's SecretSentinelValidator for the domain tier.
 *
 * <p>The same fail-closed rule guards the OIDC {@code jwks-uri}: outside an explicit local profile a
 * non-HTTPS JWKS endpoint aborts boot. The service-token validator fetches this key set over the
 * network to validate every inbound S2S token, so plaintext http exposes it to on-path tampering.
 * Local profiles keep the compose-network {@code http://keycloak:8080} endpoint allowed.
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
    requireHttpsJwksOutsideLocalProfile();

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
              + "Set PAYMENT_DATASOURCE_PASSWORD explicitly.");
    }

    log.warn("PAYMENT_DATASOURCE_PASSWORD is the local-dev sentinel — replace before any non-local deploy.");
  }

  /**
   * Fail closed on a plaintext-http JWKS endpoint outside an explicit local profile. The service-token
   * validator fetches this key set over the network for every inbound S2S token, so http:// exposes it
   * to on-path tampering. Local dev talks to Keycloak over {@code http://keycloak:8080}, so a local
   * profile keeps http allowed.
   */
  private void requireHttpsJwksOutsideLocalProfile() {
    if (SecretSentinel.isLocalProfile(env.getActiveProfiles())) {
      return;
    }
    // Match cart/catalog: a configured (non-null) jwks-uri that is not https fails closed, including
    // an empty string. Only an entirely unset property is skipped.
    String jwksUri = env.getProperty("payment.oidc.jwks-uri");
    if (jwksUri != null && !jwksUri.regionMatches(true, 0, "https://", 0, 8)) {
      throw new IllegalStateException(
          "Refusing to fetch JWKS over a non-HTTPS URL (" + jwksUri + ") outside a local profile. "
              + "Set PAYMENT_OIDC_JWKS_URI to an https:// URL.");
    }
  }
}
