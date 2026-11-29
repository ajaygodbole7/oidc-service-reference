package com.example.commerce.cart.config;

import com.example.commerce.cart.domain.CartId;
import com.example.commerce.cart.domain.CartRepository;
import com.example.commerce.cart.integration.CartHttp;
import com.example.commerce.cart.integration.HttpProductCatalog;
import com.example.commerce.cart.persistence.CartRowRepository;
import com.example.commerce.cart.persistence.PostgresCartRepository;
import com.example.commerce.cart.service.CartApplicationService;
import com.example.commerce.cart.service.ProductCatalog;
import com.example.commerce.security.CommerceJwtValidator;
import com.example.commerce.security.ServiceJwtValidator;
import com.example.commerce.security.ScopeAuthorizer;
import com.example.commerce.web.tsid.TsidGenerator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jdbc.core.JdbcAggregateTemplate;
import org.springframework.web.client.RestClient;

@Configuration
class CartConfig {

  @Bean
  CartRepository cartRepository(CartRowRepository rows, JdbcAggregateTemplate aggregateTemplate) {
    return new PostgresCartRepository(rows, aggregateTemplate);
  }

  @Bean
  ScopeAuthorizer scopeAuthorizer() {
    return new ScopeAuthorizer();
  }

  @Bean
  CommerceJwtValidator commerceJwtValidator(CartProperties properties) {
    CartProperties.Oidc oidc = properties.oidc();
    return CommerceJwtValidator.fromJwksUri(
        oidc.issuerUri().toString(), oidc.audience(), oidc.jwksUri(), oidc.rolesClaimPath(),
        oidc.allowedClients());
  }

  @Bean
  ServiceJwtValidator serviceJwtValidator(CartProperties properties) {
    CartProperties.Internal internal = properties.internal();
    return ServiceJwtValidator.fromJwksUri(
        internal.issuerUri().toString(),
        internal.audience(),
        internal.expectedClientId(),
        internal.requiredScope(),
        internal.jwksUri());
  }

  @Bean
  ProductCatalog productCatalog(CartProperties properties) {
    CartProperties.Catalog catalog = properties.catalog();
    RestClient restClient = CartHttp.catalogClient(catalog.connectTimeout(), catalog.readTimeout());
    return new HttpProductCatalog(restClient, catalog.baseUrl());
  }

  @Bean
  CartApplicationService cartApplicationService(
      CartRepository repository,
      ScopeAuthorizer scopeAuthorizer,
      ProductCatalog productCatalog,
      TsidGenerator tsid) {
    return new CartApplicationService(
        repository, scopeAuthorizer, productCatalog, () -> new CartId(tsid.newId()));
  }
}
