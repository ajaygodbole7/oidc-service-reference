package com.example.commerce.security;

import java.util.Set;

/**
 * The authenticated caller derived from a validated service JWT.
 *
 * <p>Carries only what the gates need: the subject, the coarse grants (gate 3), and a
 * non-reversible token fingerprint for trace correlation. It never carries the raw token.
 *
 * <p>Gate 3 has two kinds of grant, kept in separate sets on purpose:
 * <ul>
 *   <li>{@code scopes} — OAuth scopes from the {@code scope} claim. The client requests them, and on
 *       some IdPs the user can consent to them.</li>
 *   <li>{@code roles} — capabilities the IdP confers through group membership, read from the
 *       configured roles claim path ({@code realm_access.roles}, {@code groups}, ...). Only an IdP
 *       administrator can grant them.</li>
 * </ul>
 * Merging them would let a requestable scope that happens to share a role's name satisfy a role
 * check, so each has its own check: {@link #hasScope} and {@link #hasRole}.
 */
public record CommercePrincipal(
    String subject, Set<String> scopes, Set<String> roles, String tokenFingerprint) {

  public CommercePrincipal {
    scopes = Set.copyOf(scopes);
    roles = Set.copyOf(roles);
  }

  /** A principal with scopes only (no IdP-conferred roles). */
  public CommercePrincipal(String subject, Set<String> scopes, String tokenFingerprint) {
    this(subject, scopes, Set.of(), tokenFingerprint);
  }

  /** Gate-3 scope check: did the client obtain this OAuth scope? */
  public boolean hasScope(String scope) {
    return scopes.contains(scope);
  }

  /** Gate-3 role check: did the IdP confer this capability (via group membership)? */
  public boolean hasRole(String role) {
    return roles.contains(role);
  }
}
