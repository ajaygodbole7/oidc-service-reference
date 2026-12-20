package com.example.commerce.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Adversarial gate-2 validation against real crypto (no mocked validators): a correct token
 * is accepted, and every tampered shape — bad signature, wrong issuer/audience, expired,
 * unexpected {@code typ}, multi-aud without azp — is rejected. These are the checks a
 * dependency bump silently relaxed in {@code oidc-reference}; the suite is their teeth.
 */
class CommerceJwtValidatorTest {

  private static final String ISSUER = "https://idp.example/realms/commerce";
  private static final String AUDIENCE = "commerce-api";

  private static RSAKey signingKey;
  private static RSAKey attackerKey;
  private static JWKSource<SecurityContext> jwks;
  private static CommerceJwtValidator validator;

  @BeforeAll
  static void setUp() throws Exception {
    signingKey = new RSAKeyGenerator(2048).keyID("k1").generate();
    // Same kid, different key — exercises the bad-signature / kid-swap path.
    attackerKey = new RSAKeyGenerator(2048).keyID("k1").generate();
    jwks = new ImmutableJWKSet<>(new JWKSet(signingKey.toPublicJWK()));
    // Default constructor uses the Keycloak realm_access.roles path.
    validator = new CommerceJwtValidator(ISSUER, AUDIENCE, jwks);
  }

  @Test
  void accepts_valid_token_and_extracts_subject_and_scopes() throws Exception {
    CommercePrincipal principal = validator.validate(sign(signingKey, JOSEObjectType.JWT, base().build()));
    assertThat(principal.subject()).isEqualTo("alice");
    assertThat(principal.scopes()).containsExactlyInAnyOrder("cart:read", "cart:write");
    assertThat(principal.tokenFingerprint()).hasSize(16);
    assertThat(principal.hasScope("cart:write")).isTrue();
  }

  @Test
  void duplicate_scopes_are_deduplicated_instead_of_throwing() throws Exception {
    String token = sign(signingKey, JOSEObjectType.JWT,
        base().claim("scope", "cart:read cart:read cart:write").build());
    CommercePrincipal principal = validator.validate(token);
    assertThat(principal.scopes()).containsExactlyInAnyOrder("cart:read", "cart:write");
  }

  @Test
  void accepts_rfc9068_at_jwt_type() throws Exception {
    String token = sign(signingKey, new JOSEObjectType("at+JWT"), base().build());
    assertThat(validator.validate(token).subject()).isEqualTo("alice");
  }

  @Test
  void accepts_single_audience_string_shape() throws Exception {
    // Keycloak emits aud as a JSON string for a single audience; it must still pass.
    String token = sign(signingKey, JOSEObjectType.JWT, base().audience(AUDIENCE).build());
    assertThat(validator.validate(token).subject()).isEqualTo("alice");
  }

  @Test
  void rejects_bad_signature() throws Exception {
    String token = sign(attackerKey, JOSEObjectType.JWT, base().build());
    assertThatThrownBy(() -> validator.validate(token)).isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void rejects_wrong_issuer() throws Exception {
    String token = sign(signingKey, JOSEObjectType.JWT, base().issuer("https://evil.example").build());
    assertThatThrownBy(() -> validator.validate(token)).isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void rejects_wrong_audience() throws Exception {
    String token = sign(signingKey, JOSEObjectType.JWT, base().audience("other-api").build());
    assertThatThrownBy(() -> validator.validate(token)).isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void rejects_expired_token() throws Exception {
    String token = sign(signingKey, JOSEObjectType.JWT,
        base().expirationTime(new Date(System.currentTimeMillis() - 60_000)).build());
    assertThatThrownBy(() -> validator.validate(token)).isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void rejects_unexpected_typ() throws Exception {
    String token = sign(signingKey, new JOSEObjectType("foo"), base().build());
    assertThatThrownBy(() -> validator.validate(token)).isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void rejects_multi_audience_without_azp() throws Exception {
    String token = sign(signingKey, JOSEObjectType.JWT,
        base().audience(List.of(AUDIENCE, "other-api")).build());
    assertThatThrownBy(() -> validator.validate(token))
        .isInstanceOf(InvalidTokenException.class)
        .hasMessageContaining("azp");
  }

  @Test
  void accepts_multi_audience_with_azp() throws Exception {
    String token = sign(signingKey, JOSEObjectType.JWT,
        base().audience(List.of(AUDIENCE, "other-api")).claim("azp", "commerce-bff").build());
    assertThat(validator.validate(token).subject()).isEqualTo("alice");
  }

  @Test
  void roles_from_the_configured_claim_path_land_in_roles_not_scopes() throws Exception {
    // The merchant capability arrives as an IdP group -> realm role -> realm_access.roles array,
    // NOT as an OAuth scope. It is a role, kept in its own set: a role and a scope are different
    // grants (a role is conferred by the IdP; a scope can be requested by the client and, on some
    // IdPs, consented to by the user), so neither may stand in for the other.
    JWTClaimsSet claims = new JWTClaimsSet.Builder()
        .issuer(ISSUER)
        .audience(AUDIENCE)
        .subject("merchant")
        .claim("scope", "openid api.read")
        .claim("realm_access", Map.of("roles", List.of("user", "catalog:write")))
        .issueTime(new Date())
        .expirationTime(new Date(System.currentTimeMillis() + 300_000))
        .build();
    CommercePrincipal principal = validator.validate(sign(signingKey, JOSEObjectType.JWT, claims));

    assertThat(principal.hasRole("catalog:write")).isTrue();
    assertThat(principal.hasScope("catalog:write")).isFalse();
    assertThat(principal.scopes()).containsExactlyInAnyOrder("openid", "api.read");
    assertThat(principal.roles()).containsExactlyInAnyOrder("user", "catalog:write");
  }

  @Test
  void a_scope_named_like_a_role_does_not_confer_the_role() throws Exception {
    // If an IdP ever offers a client scope (or a consentable API permission) literally named
    // "catalog:write", any user could request it. That must not satisfy the merchant role gate.
    JWTClaimsSet claims = base().claim("scope", "cart:read catalog:write").build();
    CommercePrincipal principal = validator.validate(sign(signingKey, JOSEObjectType.JWT, claims));

    assertThat(principal.hasScope("catalog:write")).isTrue();
    assertThat(principal.hasRole("catalog:write")).isFalse();
    assertThat(principal.roles()).isEmpty();
  }

  @Test
  void array_valued_prefix_segment_does_not_leak_roles() throws Exception {
    // Path is realm_access.roles (2 segments) but realm_access is itself a JSON array of strings.
    // The prefix segment must NOT have its strings promoted: the full path was never consumed, so
    // the terminal roles array is absent and no authorities are added (fail-safe, not fail-open).
    JWTClaimsSet claims = base()
        .claim("realm_access", List.of("catalog:write", "admin"))
        .build();
    CommercePrincipal principal = validator.validate(sign(signingKey, JOSEObjectType.JWT, claims));

    assertThat(principal.hasRole("catalog:write")).isFalse();
    assertThat(principal.roles()).isEmpty();
    assertThat(principal.scopes()).containsExactlyInAnyOrder("cart:read", "cart:write");
  }

  @Test
  void accepts_token_expired_within_clock_skew() throws Exception {
    // 59s in the past is inside the pinned 60s max clock skew -> still accepted.
    String token = sign(signingKey, JOSEObjectType.JWT,
        base().expirationTime(new Date(System.currentTimeMillis() - 59_000)).build());
    assertThat(validator.validate(token).subject()).isEqualTo("alice");
  }

  @Test
  void rejects_token_expired_beyond_clock_skew() throws Exception {
    // 61s in the past is outside the pinned 60s max clock skew -> rejected.
    String token = sign(signingKey, JOSEObjectType.JWT,
        base().expirationTime(new Date(System.currentTimeMillis() - 61_000)).build());
    assertThatThrownBy(() -> validator.validate(token)).isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void blank_roles_claim_path_yields_no_extra_authorities() throws Exception {
    // Fail-safe: a disabled path never contributes authorities, even if the claim is present.
    CommerceJwtValidator noRoles = new CommerceJwtValidator(ISSUER, AUDIENCE, jwks, "  ");
    JWTClaimsSet claims = base()
        .claim("realm_access", Map.of("roles", List.of("catalog:write")))
        .build();
    CommercePrincipal principal = noRoles.validate(sign(signingKey, JOSEObjectType.JWT, claims));

    assertThat(principal.hasRole("catalog:write")).isFalse();
    assertThat(principal.roles()).isEmpty();
    assertThat(principal.scopes()).containsExactlyInAnyOrder("cart:read", "cart:write");
  }

  @Test
  void missing_roles_claim_yields_only_scope_authorities() throws Exception {
    // Configured path but no such claim in the token: scopes only, no wildcard grant.
    CommercePrincipal principal =
        validator.validate(sign(signingKey, JOSEObjectType.JWT, base().build()));
    assertThat(principal.scopes()).containsExactlyInAnyOrder("cart:read", "cart:write");
    assertThat(principal.roles()).isEmpty();
  }

  @Test
  void custom_flat_roles_claim_path_supported_for_other_idps() throws Exception {
    // Okta/Entra put groups at a top-level "groups" array; one property, no code change.
    CommerceJwtValidator oktaShape = new CommerceJwtValidator(ISSUER, AUDIENCE, jwks, "groups");
    JWTClaimsSet claims = base()
        .claim("groups", List.of("catalog:write"))
        .build();
    CommercePrincipal principal = oktaShape.validate(sign(signingKey, JOSEObjectType.JWT, claims));
    assertThat(principal.hasRole("catalog:write")).isTrue();
  }

  @Test
  void url_namespaced_roles_claim_path_is_treated_as_one_claim_name() throws Exception {
    // Auth0 commonly emits roles/permissions in a URL-shaped custom claim. Dots in the host are
    // part of the claim name, not nested-path separators.
    CommerceJwtValidator auth0Shape =
        new CommerceJwtValidator(ISSUER, AUDIENCE, jwks, "https://example.test/roles");
    JWTClaimsSet claims = base()
        .claim("https://example.test/roles", List.of("catalog:write"))
        .build();

    CommercePrincipal principal = auth0Shape.validate(sign(signingKey, JOSEObjectType.JWT, claims));

    assertThat(principal.hasRole("catalog:write")).isTrue();
  }

  // --- authorized party (azp / client_id) pin ---
  // aud=commerce-api says the token is FOR this API; it does not say WHICH client obtained it. Any
  // realm client able to get the commerce-api audience could otherwise call the user API with full
  // user authority. Pinning the authorized party to the BFF client closes that.

  private static CommerceJwtValidator pinnedToBff() {
    return new CommerceJwtValidator(
        ISSUER, AUDIENCE, jwks, CommerceJwtValidator.DEFAULT_ROLES_CLAIM_PATH, Set.of("commerce-auth"));
  }

  @Test
  void pinned_validator_accepts_a_token_obtained_by_the_bff_client() throws Exception {
    String token = sign(signingKey, JOSEObjectType.JWT, base().claim("azp", "commerce-auth").build());
    assertThat(pinnedToBff().validate(token).subject()).isEqualTo("alice");
  }

  @Test
  void pinned_validator_rejects_a_token_obtained_by_another_client() throws Exception {
    String token = sign(signingKey, JOSEObjectType.JWT, base().claim("azp", "probe-client").build());
    assertThatThrownBy(() -> pinnedToBff().validate(token)).isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void pinned_validator_falls_back_to_client_id_when_azp_is_absent() throws Exception {
    // RFC 9068 / Cognito-style access tokens name the client in client_id rather than azp.
    String accepted = sign(signingKey, JOSEObjectType.JWT, base().claim("client_id", "commerce-auth").build());
    String rejected = sign(signingKey, JOSEObjectType.JWT, base().claim("client_id", "probe-client").build());
    assertThat(pinnedToBff().validate(accepted).subject()).isEqualTo("alice");
    assertThatThrownBy(() -> pinnedToBff().validate(rejected)).isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void pinned_validator_rejects_a_token_that_names_no_client() throws Exception {
    String token = sign(signingKey, JOSEObjectType.JWT, base().build());
    assertThatThrownBy(() -> pinnedToBff().validate(token)).isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void pinned_validator_checks_azp_membership_on_multi_audience_tokens_too() throws Exception {
    String token = sign(signingKey, JOSEObjectType.JWT, base()
        .audience(List.of(AUDIENCE, "other-api"))
        .claim("azp", "probe-client")
        .build());
    assertThatThrownBy(() -> pinnedToBff().validate(token)).isInstanceOf(InvalidTokenException.class);
  }

  // --- algorithm / header / claim edge cases ---
  // These lock in behavior that today comes partly from library configuration (the RS256-only key
  // selector, the typ verifier, Nimbus claim checks). A dependency bump that relaxes any of them
  // should turn this suite red rather than silently widen what gate 2 accepts.

  @Test
  void rejects_unsigned_alg_none_token() {
    String token = new com.nimbusds.jwt.PlainJWT(
        new com.nimbusds.jose.PlainHeader.Builder().type(JOSEObjectType.JWT).build(),
        base().build()).serialize();
    assertThatThrownBy(() -> validator.validate(token)).isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void rejects_hs256_token_keyed_with_the_rsa_public_key() throws Exception {
    // Classic algorithm-confusion attack: the attacker knows the published RSA public key and uses
    // its bytes as an HMAC secret, hoping the validator picks the verifier from the token's alg.
    byte[] publicKeyAsSecret = signingKey.toRSAPublicKey().getEncoded();
    JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.HS256)
        .type(JOSEObjectType.JWT).keyID("k1").build();
    SignedJWT jwt = new SignedJWT(header, base().build());
    jwt.sign(new com.nimbusds.jose.crypto.MACSigner(publicKeyAsSecret));
    String token = jwt.serialize();
    assertThatThrownBy(() -> validator.validate(token)).isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void rejects_token_without_a_typ_header() throws Exception {
    String token = sign(signingKey, null, base().build());
    assertThatThrownBy(() -> validator.validate(token)).isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void rejects_token_not_yet_valid_beyond_clock_skew() throws Exception {
    String token = sign(signingKey, JOSEObjectType.JWT,
        base().notBeforeTime(new Date(System.currentTimeMillis() + 5 * 60_000)).build());
    assertThatThrownBy(() -> validator.validate(token)).isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void rejects_user_token_without_a_subject() throws Exception {
    String token = sign(signingKey, JOSEObjectType.JWT, base().subject(null).build());
    assertThatThrownBy(() -> validator.validate(token)).isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void rejects_user_token_with_a_blank_subject() throws Exception {
    String token = sign(signingKey, JOSEObjectType.JWT, base().subject("  ").build());
    assertThatThrownBy(() -> validator.validate(token)).isInstanceOf(InvalidTokenException.class);
  }

  // --- helpers ---

  // ----- JWKS fetched over HTTP (fromJwksUri) -----

  @Test
  void from_jwks_uri_accepts_token_signed_by_the_served_key() throws Exception {
    // Positive control for the redirect test below: the same fetch path accepts a real token,
    // so a rejection there is about the redirect, not a broken fetch.
    try (var server = new JwksRedirectFixture(signingKey, attackerKey)) {
      var remote = CommerceJwtValidator.fromJwksUri(
          ISSUER, AUDIENCE, server.jwksUri(), null, Set.of("commerce-bff"));
      String token = sign(signingKey, JOSEObjectType.JWT, base().claim("azp", "commerce-bff").build());

      assertThat(remote.validate(token).subject()).isEqualTo("alice");
    }
  }

  @Test
  void from_jwks_uri_does_not_follow_a_jwks_redirect() throws Exception {
    // A 302 at the JWKS URI must not hand key selection to another host: following it would let
    // whoever serves the redirect target sign tokens every service accepts.
    try (var server = new JwksRedirectFixture(signingKey, attackerKey)) {
      var remote = CommerceJwtValidator.fromJwksUri(
          ISSUER, AUDIENCE, server.redirectingJwksUri(), null, Set.of("commerce-bff"));
      String forged = sign(attackerKey, JOSEObjectType.JWT, base().claim("azp", "commerce-bff").build());

      assertThatThrownBy(() -> remote.validate(forged)).isInstanceOf(InvalidTokenException.class);
      assertThat(server.attackerHits).as("redirect target was contacted").hasValue(0);
    }
  }

  private static JWTClaimsSet.Builder base() {
    return new JWTClaimsSet.Builder()
        .issuer(ISSUER)
        .audience(AUDIENCE)
        .subject("alice")
        .claim("scope", "cart:read cart:write")
        .issueTime(new Date())
        .expirationTime(new Date(System.currentTimeMillis() + 300_000));
  }

  private static String sign(RSAKey key, JOSEObjectType typ, JWTClaimsSet claims) throws Exception {
    JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.RS256).type(typ).keyID("k1").build();
    SignedJWT jwt = new SignedJWT(header, claims);
    jwt.sign(new RSASSASigner(key));
    return jwt.serialize();
  }
}
