package com.example.commerce.cart.service;

import com.example.commerce.cart.domain.Cart;
import com.example.commerce.cart.domain.CartId;
import com.example.commerce.cart.domain.CartRepository;
import com.example.commerce.cart.domain.Money;
import com.example.commerce.cart.domain.ProductId;
import com.example.commerce.security.CommercePrincipal;
import com.example.commerce.security.AuthorizationDeniedException;
import com.example.commerce.security.DecisionTrace;
import com.example.commerce.security.ScopeAuthorizer;
import com.example.commerce.security.ServicePrincipal;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Transactional;

// Non-final because Spring creates a class-based proxy for the @Transactional add/remove methods.
public class CartApplicationService {

  private static final String CART_READ = "cart:read";
  private static final String CART_WRITE = "cart:write";
  private static final String CARTS_READ = "carts:read";
  private static final String CARTS_WRITE = "carts:write";
  // Trace labels for the cart owner-identity decision: cart ownership is intrinsic (server-set
  // owner_sub), so this is an attribute check against the authenticated subject in the application
  // service — mirrors order-service.
  private static final String READ = "read";
  private static final String WRITE = "write";

  private final CartRepository repository;
  private final ScopeAuthorizer scopeAuthorizer;
  private final ProductCatalog productCatalog;
  private final Supplier<CartId> cartIdGenerator;

  public CartApplicationService(
      CartRepository repository,
      ScopeAuthorizer scopeAuthorizer,
      ProductCatalog productCatalog,
      Supplier<CartId> cartIdGenerator) {
    this.repository = repository;
    this.scopeAuthorizer = scopeAuthorizer;
    this.productCatalog = productCatalog;
    this.cartIdGenerator = cartIdGenerator;
  }

  public CartResult getCurrentCart(CommercePrincipal principal) {
    DecisionTrace scopeTrace = scopeAuthorizer.requireScope(principal, CART_READ);
    // Resolved by subject server-side, so this is already the caller's own cart — the resolution
    // itself is the ownership check.
    Cart cart = repository.findByOwnerSub(principal.subject())
        .orElseThrow(() -> new CartNotFoundException("cart not found for current user"));
    DecisionTrace ownerTrace = ownerMatchTrace(principal, cart, READ);
    return new CartResult(cart, List.of(scopeTrace, ownerTrace));
  }

  public CartResult getCart(CommercePrincipal principal, CartId cartId) {
    DecisionTrace scopeTrace = scopeAuthorizer.requireScope(principal, CART_READ);
    Cart cart = repository.findById(cartId)
        .orElseThrow(() -> new CartNotFoundException("cart not found: " + bounded(cartId.value())));
    DecisionTrace ownerTrace = requireOwner(principal, cart, READ);
    return new CartResult(cart, List.of(scopeTrace, ownerTrace));
  }

  @Transactional
  public CartResult addItem(CommercePrincipal principal, AddItemCommand command) {
    DecisionTrace scopeTrace = scopeAuthorizer.requireScope(principal, CART_WRITE);
    // Price is a server-derived fact: resolve the authoritative unit price from the catalog. The
    // caller supplies only the product id and quantity, so it can never dictate what it pays. An
    // unknown product fails closed (422) rather than being added at a caller-chosen or zero price.
    Money unitPrice = productCatalog.priceOf(command.productId())
        .orElseThrow(() -> new ProductNotInCatalogException(
            "product not found: " + bounded(command.productId().value())));
    Cart cart = repository.findByOwnerSub(principal.subject()).orElse(null);
    if (cart == null) {
      // First add: mint a server-generated id and set owner_sub to the authenticated caller.
      // Ownership is intrinsic: the id comes only from the server-side generator, so any
      // client-supplied cart id is ignored.
      CartId cartId = cartIdGenerator.get();
      Cart created = new Cart(cartId, principal.subject(), List.of());
      created.addItem(command.productId(), command.quantity(), unitPrice);
      try {
        repository.save(created);
        return new CartResult(created, List.of(scopeTrace, ownerMatchTrace(principal, created, WRITE)));
      } catch (DuplicateKeyException concurrentCreate) {
        // A concurrent first-add already created this owner's cart; fall through and add to it.
        cart = repository.findByOwnerSub(principal.subject())
            .orElseThrow(() -> concurrentCreate);
      }
    }
    DecisionTrace ownerTrace = ownerMatchTrace(principal, cart, WRITE);
    cart.addItem(command.productId(), command.quantity(), unitPrice);
    repository.save(cart);
    return new CartResult(cart, List.of(scopeTrace, ownerTrace));
  }

  @Transactional
  public CartResult removeItem(CommercePrincipal principal, ProductId productId) {
    DecisionTrace scopeTrace = scopeAuthorizer.requireScope(principal, CART_WRITE);
    Cart cart = repository.findByOwnerSub(principal.subject())
        .orElseThrow(() -> new CartNotFoundException("cart not found for current user"));
    DecisionTrace ownerTrace = ownerMatchTrace(principal, cart, WRITE);
    cart.removeItem(productId);
    repository.save(cart);
    return new CartResult(cart, List.of(scopeTrace, ownerTrace));
  }

  @Transactional
  public Cart snapshotForCheckout(ServicePrincipal servicePrincipal, String subject) {
    requireServiceScope(servicePrincipal, CARTS_READ);
    return repository.findByOwnerSub(subject)
        .orElseThrow(() -> new CartNotFoundException("cart not found for subject"));
  }

  @Transactional
  public void clearAfterCheckout(ServicePrincipal servicePrincipal, String subject, CartId cartId) {
    requireServiceScope(servicePrincipal, CARTS_WRITE);
    Cart cart = repository.findByOwnerSub(subject)
        .orElseThrow(() -> new CartNotFoundException("cart not found for subject"));
    if (!cart.id().equals(cartId)) {
      throw new CartNotFoundException("cart not found: " + bounded(cartId.value()));
    }
    cart.clearItems();
    repository.save(cart);
  }

  // Cart ownership is intrinsic (server-set owner_sub), so access is an owner-identity check in the
  // application service against the authenticated subject. A non-owner is reported as not found so
  // cart ids cannot be enumerated by non-owners.
  private DecisionTrace requireOwner(CommercePrincipal principal, Cart cart, String permission) {
    if (!cart.ownerSub().equals(principal.subject())) {
      throw new CartNotFoundException("cart not found: " + bounded(cart.id().value()));
    }
    return ownerMatchTrace(principal, cart, permission);
  }

  private static DecisionTrace ownerMatchTrace(
      CommercePrincipal principal, Cart cart, String permission) {
    return DecisionTrace.owner(
        true,
        "user:" + principal.subject(),
        "cart:" + cart.id().value(),
        permission,
        "owner_match");
  }

  // A caller-supplied id (the cart id path variable or the product id) is echoed into the RFC 9457
  // detail and the WARN/INFO log line, so strip CR/LF and cap the length: a hostile id cannot then
  // forge log lines or reflect unbounded input. Mirrors ProductNotFoundException.bounded() in
  // catalog-service and the bounded-evidence rule in CommercePrincipalFilter.
  private static String bounded(String value) {
    String sanitized = value.replaceAll("[\\r\\n]+", " ");
    return sanitized.length() > 32 ? sanitized.substring(0, 32) + "..." : sanitized;
  }

  private static void requireServiceScope(ServicePrincipal principal, String scope) {
    if (!principal.hasScope(scope)) {
      throw new AuthorizationDeniedException(
          "missing required service scope " + scope,
          DecisionTrace.scope(false, scope, "service:" + principal.clientId(), principal.tokenFingerprint()));
    }
  }
}
