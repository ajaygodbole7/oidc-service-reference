/**
 * Shared security primitives for the commerce platform: gate-2 JWT validation
 * ({@link com.example.commerce.security.CommerceJwtValidator}), the payment
 * service-to-service gate ({@link com.example.commerce.security.ServiceJwtValidator}),
 * authenticated principals, the gate-3 scope authorizer
 * ({@link com.example.commerce.security.ScopeAuthorizer}), and decision traces.
 *
 * <p>Raw JWTs stay at this boundary; domain objects never receive raw tokens.
 */
@NullMarked
package com.example.commerce.security;

import org.jspecify.annotations.NullMarked;
