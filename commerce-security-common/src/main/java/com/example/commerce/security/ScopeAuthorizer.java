package com.example.commerce.security;

/**
 * Gate 3 of the three-gate ladder: coarse action authorization. Two explicit checks over two separate
 * grants — {@link #requireScope} for OAuth scopes, {@link #requireRole} for IdP-conferred roles — so
 * the call site states which kind of grant an action needs.
 */
public final class ScopeAuthorizer {

  public DecisionTrace requireScope(CommercePrincipal principal, String scope) {
    if (scope == null || scope.isBlank()) {
      DecisionTrace trace = DecisionTrace.scope(
          false, "(blank)", principal.subject(), principal.tokenFingerprint());
      throw new AuthorizationDeniedException("scope is required", trace);
    }

    boolean allowed = principal.hasScope(scope);
    DecisionTrace trace = DecisionTrace.scope(
        allowed, scope, principal.subject(), principal.tokenFingerprint());
    if (!allowed) {
      throw new AuthorizationDeniedException("missing required scope " + scope, trace);
    }
    return trace;
  }

  public DecisionTrace requireRole(CommercePrincipal principal, String role) {
    if (role == null || role.isBlank()) {
      DecisionTrace trace = DecisionTrace.role(
          false, "(blank)", principal.subject(), principal.tokenFingerprint());
      throw new AuthorizationDeniedException("role is required", trace);
    }

    boolean allowed = principal.hasRole(role);
    DecisionTrace trace = DecisionTrace.role(
        allowed, role, principal.subject(), principal.tokenFingerprint());
    if (!allowed) {
      throw new AuthorizationDeniedException("missing required role " + role, trace);
    }
    return trace;
  }
}
