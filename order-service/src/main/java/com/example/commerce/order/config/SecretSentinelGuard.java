package com.example.commerce.order.config;

import com.example.commerce.security.SecretSentinel;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Boot-time fail-closed guard against shipping a committed dev secret to a non-local profile.
 * order-service seeds dev defaults for its datasource password and the inter-service client secrets
 * used to call cart-service and payment-service; each default carries the marker
 * {@value SecretSentinel#MARKER} (shared via {@link SecretSentinel}).
 *
 * <p>The guard fails closed: any secret still holding the sentinel aborts boot under
 * <em>any</em> profile that is not an explicit local-dev profile (local/dev/test) — including
 * when no profile is active at all, so a copied artifact that forgets to set a profile cannot
 * ship a dev sentinel with only a WARN. Only an explicit local profile downgrades to a WARN.
 * The check runs at bean initialization ({@link PostConstruct}) so it aborts before the
 * embedded web server begins accepting traffic — not after, the way an ApplicationReadyEvent
 * listener would. This mirrors auth-service's SecretSentinelValidator for the domain tier.
 *
 * <p>The same fail-closed rule guards the OIDC {@code jwks-uri}: outside an explicit local profile a
 * non-HTTPS JWKS endpoint aborts boot. The key set is fetched over the network to validate every
 * inbound token, so plaintext http exposes it to on-path tampering. Local profiles keep the
 * compose-network {@code http://keycloak:8080} endpoint allowed.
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
    String paymentClientSecret = env.getProperty("order.payment.client-secret");
    String cartClientSecret = env.getProperty("order.cart.client-secret");

    boolean datasourceIsSentinel = SecretSentinel.containsSentinel(datasourcePassword);
    boolean paymentClientSecretIsSentinel = SecretSentinel.containsSentinel(paymentClientSecret);
    boolean cartClientSecretIsSentinel = SecretSentinel.containsSentinel(cartClientSecret);

    if (!datasourceIsSentinel && !paymentClientSecretIsSentinel && !cartClientSecretIsSentinel) {
      return;
    }

    if (!SecretSentinel.isLocalProfile(env.getActiveProfiles())) {
      // Fail-closed: only an explicit local-dev profile may run with dev secrets. The
      // exception aborts bean initialization, so the web server never starts and
      // SpringApplication.run() exits non-zero.
      throw new IllegalStateException(
          "Refusing to run with default dev secrets outside a local profile. Set "
              + "ORDER_DATASOURCE_PASSWORD, ORDER_CART_CLIENT_SECRET, and "
              + "ORDER_PAYMENT_CLIENT_SECRET explicitly.");
    }

    if (datasourceIsSentinel) {
      log.warn("ORDER_DATASOURCE_PASSWORD is the local-dev sentinel — replace before any non-local deploy.");
    }
    if (paymentClientSecretIsSentinel) {
      log.warn("ORDER_PAYMENT_CLIENT_SECRET is the local-dev sentinel — replace before any non-local deploy.");
    }
    if (cartClientSecretIsSentinel) {
      log.warn("ORDER_CART_CLIENT_SECRET is the local-dev sentinel — replace before any non-local deploy.");
    }
  }

  /**
   * Fail closed on a plaintext-http JWKS endpoint outside an explicit local profile. The token
   * validator fetches this key set over the network for every inbound token, so http:// exposes it
   * to on-path tampering. Local dev talks to Keycloak over {@code http://keycloak:8080}, so a local
   * profile keeps http allowed.
   */
  private void requireHttpsJwksOutsideLocalProfile() {
    if (SecretSentinel.isLocalProfile(env.getActiveProfiles())) {
      return;
    }
    // Match cart/catalog: a configured (non-null) jwks-uri that is not https fails closed, including
    // an empty string. Only an entirely unset property is skipped.
    String jwksUri = env.getProperty("order.oidc.jwks-uri");
    if (jwksUri != null && !jwksUri.regionMatches(true, 0, "https://", 0, 8)) {
      throw new IllegalStateException(
          "Refusing to fetch JWKS over a non-HTTPS URL (" + jwksUri + ") outside a local profile. "
              + "Set ORDER_OIDC_JWKS_URI to an https:// URL.");
    }
  }
}
