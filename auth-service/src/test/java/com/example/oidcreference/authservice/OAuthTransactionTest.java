package com.example.oidcreference.authservice;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class OAuthTransactionTest {

  @Test
  void toStringRedactsVerifierAndNonce() {
    // The record's auto-generated toString would dump the PKCE verifier and
    // nonce; any accidental log/exception interpolation must never leak them.
    // Non-sensitive fields stay visible for debuggability.
    OAuthTransaction tx = new OAuthTransaction(
        "super-secret-pkce-verifier",
        "super-secret-nonce",
        "/api/user-data",
        Instant.now(),
        "cookie-hash");

    String rendered = tx.toString();

    assertThat(rendered)
        .as("the PKCE verifier and nonce must never appear in toString")
        .doesNotContain("super-secret-pkce-verifier")
        .doesNotContain("super-secret-nonce")
        .contains("<redacted>");
    assertThat(rendered)
        .as("non-sensitive fields stay visible for debuggability")
        .contains("/api/user-data")
        .contains("cookie-hash");
  }
}
