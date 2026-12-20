package com.example.oidcreference.authservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKMatcher;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.oauth2.sdk.http.HTTPRequest;
import java.net.URI;
import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

class IdpHttpTest {

  private static final String ISSUER = "http://idp.example/realms/commerce";
  private static final String INTERNAL_AUDIENCE = "commerce-auth-internal";

  private static RSAKey idpKey;
  private static RSAKey attackerKey;

  @BeforeAll
  static void keys() throws Exception {
    idpKey = new RSAKeyGenerator(2048).keyID("k1").generate();
    // Same kid, different key: the attacker's JWKS answers the same key lookup.
    attackerKey = new RSAKeyGenerator(2048).keyID("k1").generate();
  }

  // ----- token exchange, refresh, discovery (Nimbus HTTPRequest) -----

  // Every IdP call (token exchange, refresh, discovery) goes through IdpHttp,
  // so this pins the redirect policy for all three, not just the one the
  // behavioral test in AuthorizationCodeTokenExchangeClientTest drives.
  @Test
  void idpRequestsDoNotFollowRedirects() {
    var request = new HTTPRequest(HTTPRequest.Method.POST, URI.create("http://idp.example/token"));

    IdpHttp.withTimeouts(request, Duration.ofSeconds(1), Duration.ofSeconds(3));

    assertThat(request.getFollowRedirects()).isFalse();
  }

  // ----- JWKS behind ID-token and logout-token validation (Nimbus JWKSource) -----

  @Test
  void jwksSourceReturnsTheKeyServedAtTheJwksUri() throws Exception {
    // Positive control for the redirect test below.
    try (var server = new JwksRedirectFixture(idpKey, attackerKey)) {
      List<JWK> keys = IdpHttp.jwksSource(server.jwksUri()).get(byKid("k1"), null);

      assertThat(keys).singleElement()
          .satisfies(k -> assertThat(k.toRSAKey().getModulus()).isEqualTo(idpKey.getModulus()));
    }
  }

  @Test
  void jwksSourceDoesNotFollowAJwksRedirect() throws Exception {
    // The JWKS decides which keys sign valid ID tokens and logout tokens. Following a 302 would
    // let the redirect target pick them.
    try (var server = new JwksRedirectFixture(idpKey, attackerKey)) {
      var source = IdpHttp.jwksSource(server.redirectingJwksUri());

      List<JWK> keys;
      try {
        keys = source.get(byKid("k1"), null);
      } catch (Exception failedClosed) {
        keys = List.of();
      }

      assertThat(keys).isEmpty();
      assertThat(server.attackerHits).as("redirect target was contacted").hasValue(0);
    }
  }

  // ----- JWKS behind the internal resolve decoder (Spring NimbusJwtDecoder) -----

  @Test
  void internalDecoderAcceptsATokenSignedByTheServedKey() throws Exception {
    // Positive control for the redirect test below.
    try (var server = new JwksRedirectFixture(idpKey, attackerKey)) {
      JwtDecoder decoder = new SecurityConfig().internalJwtDecoder(props(server.jwksUri()));

      assertThat(decoder.decode(internalToken(idpKey)).getSubject()).isEqualTo("service-account");
    }
  }

  @Test
  void internalDecoderDoesNotFollowAJwksRedirect() throws Exception {
    try (var server = new JwksRedirectFixture(idpKey, attackerKey)) {
      JwtDecoder decoder =
          new SecurityConfig().internalJwtDecoder(props(server.redirectingJwksUri()));
      String forged = internalToken(attackerKey);

      assertThatThrownBy(() -> decoder.decode(forged)).isInstanceOf(JwtException.class);
      assertThat(server.attackerHits).as("redirect target was contacted").hasValue(0);
    }
  }

  private static JWKSelector byKid(String kid) {
    return new JWKSelector(new JWKMatcher.Builder().keyID(kid).build());
  }

  private static String internalToken(RSAKey key) throws Exception {
    var jwt = new SignedJWT(
        new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("k1").build(),
        new JWTClaimsSet.Builder()
            .issuer(ISSUER)
            .audience(INTERNAL_AUDIENCE)
            .subject("service-account")
            .issueTime(new Date())
            .expirationTime(new Date(System.currentTimeMillis() + 60_000))
            .build());
    jwt.sign(new RSASSASigner(key));
    return jwt.serialize();
  }

  private static AuthProperties props(URI jwksUri) {
    return new AuthProperties(
        "", Duration.ofSeconds(60),
        Duration.ofSeconds(1800), Duration.ofSeconds(28800),
        null,
        URI.create(ISSUER), null, null, jwksUri, null,
        "commerce-auth", "test-secret", Set.of("openid"),
        List.of("realm_access", "roles"),
        "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        true, "commerce-api-gateway", INTERNAL_AUDIENCE,
        Duration.ofSeconds(1), Duration.ofSeconds(3), "");
  }
}
