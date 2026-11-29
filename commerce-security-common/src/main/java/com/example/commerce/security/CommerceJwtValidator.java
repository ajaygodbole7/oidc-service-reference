package com.example.commerce.security;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.ParseException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Gate 2 of the three-gate ladder: validates the gateway-injected service JWT and maps it to
 * a {@link CommercePrincipal}.
 *
 * <p>Hardened the way {@code oidc-reference} learned the hard way, with the checks kept
 * explicit so a dependency bump cannot silently relax them:
 * <ul>
 *   <li>RS256 signature against the IdP JWKS;</li>
 *   <li>issuer match and {@code aud=commerce-api}, accepting Keycloak's single-audience
 *       string shape and the multi-audience array shape;</li>
 *   <li>expiry (via the claims verifier);</li>
 *   <li>{@code typ} restricted to {@code JWT} or {@code at+JWT} (RFC 9068);</li>
 *   <li>an explicit azp-on-multi-audience guard.</li>
 * </ul>
 *
 * <p>Gate-3 grants come from two provider-agnostic sources, kept in two separate sets on the
 * {@link CommercePrincipal}:
 * <ul>
 *   <li>{@code scopes}: the space-delimited OAuth {@code scope} claim; and</li>
 *   <li>{@code roles}: a role/group array reached by a <em>configurable claim path</em>
 *       ({@code rolesClaimPath}). The path is exactly what varies across IdPs; the code
 *       does not: Keycloak {@code realm_access.roles}, Entra ID {@code roles} or
 *       {@code groups}, Okta {@code groups}, Cognito {@code cognito:groups}, Auth0 a
 *       namespaced claim like {@code https://app.example/roles}.</li>
 * </ul>
 * A merchant's {@code catalog:write} capability arrives as IdP group membership (Keycloak
 * group -> realm role -> {@code realm_access.roles}) and is checked with
 * {@code requireRole("catalog:write")}. It is deliberately NOT merged into the scopes: a scope
 * is client-requestable, so a same-named scope must never satisfy a role check.
 *
 * <p>The path is fail-safe, not fail-open: a null/blank path, a missing claim, or a
 * non-array value yields no extra authorities (never a wildcard grant).
 *
 * <p>Uses focused Nimbus JOSE rather than Spring OAuth2 Resource Server auto-configuration,
 * so the three gates stay visible in service code.
 */
public final class CommerceJwtValidator implements TokenValidator {

  private static final JWSAlgorithm RS256 = JWSAlgorithm.RS256;
  private static final JOSEObjectType AT_JWT = new JOSEObjectType("at+JWT");

  /**
   * Default roles-claim path for the local Keycloak realm's {@code realm roles} mapper,
   * which emits the nested {@code realm_access.roles} array. Dotted-path form; segments are
   * split on {@code '.'}.
   */
  public static final String DEFAULT_ROLES_CLAIM_PATH = "realm_access.roles";

  private final DefaultJWTProcessor<SecurityContext> processor;

  /** Split roles-claim path segments; empty when no roles claim is configured. */
  private final List<String> rolesClaimPath;

  /**
   * Clients allowed to have obtained the token (its authorized party: {@code azp}, else
   * {@code client_id}). Empty = not pinned. {@code aud} says the token is FOR this API; this says
   * WHICH client obtained it, so a second realm client that can reach the API audience cannot call
   * the user API with full user authority.
   */
  private final Set<String> allowedClients;

  /**
   * Build a validator over an explicit JWKS source. Package-private so tests can inject an
   * in-memory JWK set; production code uses {@link #fromJwksUri}.
   */
  CommerceJwtValidator(String issuer, String audience, JWKSource<SecurityContext> jwks) {
    this(issuer, audience, jwks, DEFAULT_ROLES_CLAIM_PATH);
  }

  /**
   * Build a validator with an explicit roles-claim path. A null/blank path disables the
   * roles source entirely (only OAuth {@code scope} authorities remain).
   */
  CommerceJwtValidator(
      String issuer, String audience, JWKSource<SecurityContext> jwks, @Nullable String rolesClaimPath) {
    this(issuer, audience, jwks, rolesClaimPath, Set.of());
  }

  /** As above, additionally pinning the token's authorized party to {@code allowedClients}. */
  CommerceJwtValidator(
      String issuer,
      String audience,
      JWKSource<SecurityContext> jwks,
      @Nullable String rolesClaimPath,
      Set<String> allowedClients) {
    var p = new DefaultJWTProcessor<SecurityContext>();
    p.setJWSKeySelector(new JWSVerificationKeySelector<>(RS256, jwks));
    p.setJWSTypeVerifier(new DefaultJOSEObjectTypeVerifier<>(Set.of(JOSEObjectType.JWT, AT_JWT)));
    var claimsVerifier = new DefaultJWTClaimsVerifier<SecurityContext>(
        Set.of(audience),
        new JWTClaimsSet.Builder().issuer(issuer).build(),
        Set.of("sub", "exp"),
        Set.of());
    // Pin the allowed clock skew explicitly (AGENTS.md: keep security-relevant behavior in code,
    // not delegated to a library default a Nimbus/Spring bump could silently change). 60s matches
    // Nimbus's current default, so behavior is unchanged — this locks it in.
    claimsVerifier.setMaxClockSkew(60);
    p.setJWTClaimsSetVerifier(claimsVerifier);
    this.processor = p;
    this.rolesClaimPath = splitPath(rolesClaimPath);
    this.allowedClients = Set.copyOf(allowedClients);
  }

  /**
   * Build a validator that fetches and caches the IdP JWKS. The cache settings mirror the
   * auth-service: TTL above the refresh-ahead trigger, outage-tolerant, rate-limited. Uses
   * {@link #DEFAULT_ROLES_CLAIM_PATH}; use {@link #fromJwksUri(String, String, URI, String)}
   * for a provider-specific path.
   */
  public static CommerceJwtValidator fromJwksUri(String issuer, String audience, URI jwksUri) {
    return fromJwksUri(issuer, audience, jwksUri, DEFAULT_ROLES_CLAIM_PATH);
  }

  /**
   * Build a JWKS-backed validator with a provider-specific roles-claim path. See the class
   * javadoc for the per-IdP path matrix.
   */
  public static CommerceJwtValidator fromJwksUri(
      String issuer, String audience, URI jwksUri, @Nullable String rolesClaimPath) {
    return fromJwksUri(issuer, audience, jwksUri, rolesClaimPath, Set.of());
  }

  /**
   * Build a JWKS-backed validator that also pins the authorized party ({@code azp}, else
   * {@code client_id}) to {@code allowedClients}; an empty set leaves it unpinned.
   */
  public static CommerceJwtValidator fromJwksUri(
      String issuer,
      String audience,
      URI jwksUri,
      @Nullable String rolesClaimPath,
      Set<String> allowedClients) {
    try {
      JWKSource<SecurityContext> jwks = JWKSourceBuilder.create(jwksUri.toURL())
          .retrying(true)
          .rateLimited(60_000L)
          .cache(600_000L, 15_000L)
          .refreshAheadCache(300_000L, true)
          .outageTolerant(900_000L)
          .build();
      return new CommerceJwtValidator(issuer, audience, jwks, rolesClaimPath, allowedClients);
    } catch (Exception e) {
      throw new IllegalStateException("Failed to initialize JWT validator from JWKS URI", e);
    }
  }

  /** Validate the token and map it to a principal, or throw. Fail closed. */
  @Override
  public CommercePrincipal validate(String token) {
    JWTClaimsSet claims;
    try {
      claims = processor.process(token, null);
    } catch (Exception e) {
      throw new InvalidTokenException("service JWT failed validation", e);
    }
    try {
      enforceAuthorizedParty(claims);
      enforceAllowedClient(claims);
      // The verifier above requires sub to be PRESENT, but a whitespace-only sub would still pass and
      // become the identity every owner_sub check compares against. Fail closed on a blank subject.
      String subject = claims.getSubject();
      if (subject == null || subject.isBlank()) {
        throw new InvalidTokenException("user token has a blank subject");
      }
      // Scopes and roles stay separate: the scope claim is requestable by the client, while the
      // roles claim path carries what the IdP conferred via group membership. Merging them would
      // let a same-named scope satisfy a role check (see CommercePrincipal).
      return new CommercePrincipal(
          subject, scopes(claims), rolesFromClaimPath(claims), fingerprint(token));
    } catch (InvalidTokenException e) {
      throw e;
    } catch (RuntimeException e) {
      throw new InvalidTokenException("service JWT failed validation", e);
    }
  }


  // Multi-audience tokens MUST carry azp — the OIDC structural signal for the authorized party, kept
  // explicit rather than delegated to a library default that has shifted between releases.
  //
  // azp is deliberately NOT required on single-audience tokens: those are authorized by the
  // aud=commerce-api check alone. Demanding azp unconditionally would reject valid tokens from
  // IdPs that do not emit it on single-audience tokens (e.g. Cognito carries client_id, not azp),
  // breaking the provider-agnostic contract. OIDC only mandates azp when more than one audience is
  // present, which is exactly the condition enforced here.
  // Provider-agnostic authorized party: OIDC azp when present (Keycloak, Entra, Okta, Auth0), else
  // the RFC 9068 / Cognito client_id claim. When a pin is configured, a token that names no client
  // or names a client outside the set fails closed.
  private void enforceAllowedClient(JWTClaimsSet claims) {
    if (allowedClients.isEmpty()) {
      return;
    }
    String party = stringClaim(claims, "azp");
    if (party == null) {
      party = stringClaim(claims, "client_id");
    }
    if (party == null || !allowedClients.contains(party)) {
      throw new InvalidTokenException("token was not obtained by an allowed client");
    }
  }

  private static void enforceAuthorizedParty(JWTClaimsSet claims) {
    List<String> audiences = claims.getAudience();
    if (audiences != null && audiences.size() > 1 && stringClaim(claims, "azp") == null) {
      throw new InvalidTokenException("multi-audience token is missing azp");
    }
  }

  private static Set<String> scopes(JWTClaimsSet claims) {
    String scope = stringClaim(claims, "scope");
    if (scope == null || scope.isBlank()) {
      return Set.of();
    }
    return new LinkedHashSet<>(List.of(scope.trim().split("\\s+")));
  }

  // Walk the configured claim path to a (possibly nested) JSON array of role/group strings.
  // Fail-safe: an unconfigured path, a missing/blank claim, or a non-array value yields no
  // authorities — never a wildcard grant.
  private Set<String> rolesFromClaimPath(JWTClaimsSet claims) {
    if (rolesClaimPath.isEmpty()) {
      return Set.of();
    }
    Object node = claims.getClaims().get(rolesClaimPath.get(0));
    int depth = 1;
    for (; depth < rolesClaimPath.size() && node instanceof Map<?, ?> map; depth++) {
      node = map.get(rolesClaimPath.get(depth));
    }
    // Only accept roles when the ENTIRE path was walked. If the loop stopped early because a
    // non-final segment was not a Map (e.g. a prefix segment that is itself a JSON array), the
    // terminal segment was never consumed — deny rather than promote the prefix node's strings.
    if (depth < rolesClaimPath.size() || !(node instanceof List<?> list)) {
      return Set.of();
    }
    Set<String> roles = new LinkedHashSet<>();
    for (Object element : list) {
      if (element instanceof String s && !s.isBlank()) {
        roles.add(s);
      }
    }
    return roles;
  }

  // Dotted path -> ordered segments; null/blank yields an empty list (roles source off).
  private static List<String> splitPath(@Nullable String path) {
    if (path == null || path.isBlank()) {
      return List.of();
    }
    String trimmed = path.trim();
    if (trimmed.contains("://")) {
      return List.of(trimmed);
    }
    return Arrays.stream(trimmed.split("\\.")).filter(s -> !s.isBlank()).toList();
  }

  private static @Nullable String stringClaim(JWTClaimsSet claims, String name) {
    try {
      return claims.getStringClaim(name);
    } catch (ParseException e) {
      return null;
    }
  }

  // Non-reversible correlation handle for the Security Trace — never the raw token.
  private static String fingerprint(String token) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256")
          .digest(token.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest).substring(0, 16);
    } catch (Exception e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }
}
