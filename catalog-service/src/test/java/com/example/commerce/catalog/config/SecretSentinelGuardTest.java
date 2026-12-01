package com.example.commerce.catalog.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.env.MockEnvironment;

/**
 * Focused unit tests for catalog-service's boot-time sentinel guard. Avoids @SpringBootTest because
 * the guard's behavior is entirely a function of the resolved properties + the active profiles; we
 * want fast, single-purpose assertions. The guard covers catalog-service's datasource-password
 * sentinel and, outside a local profile, the JWKS URI scheme (http is a MITM vector for forged
 * tokens, so it is rejected unless a local profile is active).
 */
@ExtendWith(OutputCaptureExtension.class)
class SecretSentinelGuardTest {
  private static final String DATASOURCE_SENTINEL =
      "LOCAL_DEV_CATALOG_DB_PASSWORD__CHANGE_BEFORE_DEPLOY";
  private static final String HTTP_JWKS =
      "http://keycloak:8080/realms/oidc-service-reference/protocol/openid-connect/certs";
  private static final String HTTPS_JWKS =
      "https://idp.example.com/realms/oidc-service-reference/protocol/openid-connect/certs";

  @Test
  void allowsHttpJwks_andWarnsOnSentinel_underLocalProfile(CapturedOutput out) {
    // Local dev talks to http://keycloak:8080 over the compose network: http JWKS is allowed and
    // the dev-default datasource sentinel only warns.
    var env = new MockEnvironment();
    env.setActiveProfiles("local");
    env.setProperty("catalog.oidc.jwks-uri", HTTP_JWKS);
    env.setProperty("spring.datasource.password", DATASOURCE_SENTINEL);
    new SecretSentinelGuard(env).validateOnStartup();
    assertThat(out.getOut()).contains("local-dev sentinel");
  }

  @Test
  void refusesToStart_whenJwksIsHttp_underNonLocalProfile() {
    // A real (non-sentinel) datasource password proves the JWKS check fires on its own, in the
    // exact production shape where the secrets are fine but the JWKS scheme is not.
    var env = new MockEnvironment();
    env.setActiveProfiles("staging");
    env.setProperty("catalog.oidc.jwks-uri", HTTP_JWKS);
    env.setProperty("spring.datasource.password", "real-password");
    assertThatThrownBy(() -> new SecretSentinelGuard(env).validateOnStartup())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("non-https")
        .hasMessageContaining("CATALOG_OIDC_JWKS_URI");
  }

  @Test
  void allowsHttpsJwks_underNonLocalProfile() {
    var env = new MockEnvironment();
    env.setActiveProfiles("staging");
    env.setProperty("catalog.oidc.jwks-uri", HTTPS_JWKS);
    env.setProperty("spring.datasource.password", "real-password");
    // https JWKS + a real datasource password is a clean non-local boot.
    org.assertj.core.api.Assertions.assertThatCode(() -> new SecretSentinelGuard(env).validateOnStartup()).doesNotThrowAnyException();
  }

  @Test
  void refusesToStart_whenDatasourceSentinelUnderNonLocalProfile() {
    var env = new MockEnvironment();
    env.setActiveProfiles("staging");
    env.setProperty("catalog.oidc.jwks-uri", HTTPS_JWKS);
    env.setProperty("spring.datasource.password", DATASOURCE_SENTINEL);
    assertThatThrownBy(() -> new SecretSentinelGuard(env).validateOnStartup())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("CATALOG_DATASOURCE_PASSWORD");
  }
}
