package com.example.commerce.payment.config;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/**
 * Focused unit tests for payment-service's boot-time guard, covering the jwks-uri transport check.
 * Outside an explicit local profile the JWKS endpoint must be https, so the service-token
 * validation key set is never fetched over a tamperable plaintext connection; a local profile keeps
 * the compose-network http://keycloak:8080 endpoint allowed. Avoids @SpringBootTest because the
 * guard's behavior is entirely a function of the resolved properties + the active profiles.
 */
class SecretSentinelGuardTest {
  private static final String HTTP_JWKS =
      "http://keycloak:8080/realms/oidc-service-reference/protocol/openid-connect/certs";

  @Test
  void allowsHttpJwksUnderLocalProfile() {
    // Local dev validates S2S tokens against Keycloak over http://keycloak:8080 on the compose
    // network, so an explicit local profile must keep the http jwks-uri allowed.
    var env = new MockEnvironment();
    env.setActiveProfiles("local");
    env.setProperty("payment.oidc.jwks-uri", HTTP_JWKS);
    env.setProperty("spring.datasource.password", "real-password");
    // Reaching here without throwing is the assertion: local profile keeps http jwks allowed.
    new SecretSentinelGuard(env).validateOnStartup();
  }

  @Test
  void refusesToStart_whenJwksUriIsHttpUnderNonLocalProfile() {
    // Outside a local profile the JWKS endpoint must be https so the token-validation key set is
    // never fetched over a tamperable plaintext connection.
    var env = new MockEnvironment();
    env.setActiveProfiles("staging");
    env.setProperty("payment.oidc.jwks-uri", HTTP_JWKS);
    env.setProperty("spring.datasource.password", "real-password");
    assertThatThrownBy(() -> new SecretSentinelGuard(env).validateOnStartup())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("PAYMENT_OIDC_JWKS_URI");
  }

  @Test
  void refusesToStart_whenJwksUriIsBlankUnderNonLocalProfile() {
    // A configured-but-empty jwks-uri is a misconfiguration, not "unset": it must fail closed
    // outside a local profile, matching cart/catalog (an empty string is not https).
    var env = new MockEnvironment();
    env.setActiveProfiles("staging");
    env.setProperty("payment.oidc.jwks-uri", "");
    env.setProperty("spring.datasource.password", "real-password");
    assertThatThrownBy(() -> new SecretSentinelGuard(env).validateOnStartup())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("PAYMENT_OIDC_JWKS_URI");
  }
}
