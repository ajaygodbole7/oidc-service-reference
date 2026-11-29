package com.example.commerce.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Gate 3 has two explicit checks over two separate grants: {@code requireScope} for OAuth scopes the
 * client requested, {@code requireRole} for capabilities the IdP conferred through group
 * membership. Neither set may satisfy the other's check.
 */
class ScopeAuthorizerTest {

  private final ScopeAuthorizer authorizer = new ScopeAuthorizer();

  @Test
  void require_role_allows_a_principal_holding_the_role() {
    CommercePrincipal merchant =
        new CommercePrincipal("merchant", Set.of("api.read"), Set.of("catalog:write"), "fp-merchant");

    DecisionTrace trace = authorizer.requireRole(merchant, "catalog:write");

    assertThat(trace.allowed()).isTrue();
    assertThat(trace.gate()).isEqualTo("scope");
    assertThat(trace.reason()).isEqualTo("role_present");
    assertThat(trace.evidence()).containsEntry("role", "catalog:write");
  }

  @Test
  void require_role_denies_when_the_name_is_only_present_as_a_scope() {
    CommercePrincipal scopeOnly =
        new CommercePrincipal("alice", Set.of("catalog:write"), Set.of(), "fp-alice");

    assertThatThrownBy(() -> authorizer.requireRole(scopeOnly, "catalog:write"))
        .isInstanceOf(AuthorizationDeniedException.class)
        .hasMessageContaining("missing required role catalog:write");
  }

  @Test
  void require_scope_denies_when_the_name_is_only_present_as_a_role() {
    CommercePrincipal roleOnly =
        new CommercePrincipal("merchant", Set.of(), Set.of("cart:write"), "fp-merchant");

    assertThatThrownBy(() -> authorizer.requireScope(roleOnly, "cart:write"))
        .isInstanceOf(AuthorizationDeniedException.class);
  }

  @Test
  void require_role_fails_closed_on_a_blank_role() {
    CommercePrincipal merchant =
        new CommercePrincipal("merchant", Set.of(), Set.of("catalog:write"), "fp-merchant");

    assertThatThrownBy(() -> authorizer.requireRole(merchant, " "))
        .isInstanceOf(AuthorizationDeniedException.class);
  }
}
