package com.example.commerce.cart.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.commerce.cart.domain.Cart;
import com.example.commerce.cart.domain.CartId;
import com.example.commerce.cart.domain.CartRepository;
import com.example.commerce.cart.domain.Money;
import com.example.commerce.cart.domain.ProductId;
import com.example.commerce.cart.domain.Quantity;
import com.example.commerce.security.AuthorizationDeniedException;
import com.example.commerce.security.CommercePrincipal;
import com.example.commerce.security.DecisionTrace;
import com.example.commerce.security.ServicePrincipal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

/**
 * Cart authorizes ownership as intrinsic data: gate 3 is the {@code cart:read}/{@code cart:write}
 * scope check, then an owner-identity check ({@code cart.ownerSub == token subject}) in the
 * application service. Access is authorized by the intrinsic owner_sub check in the application
 * service; a non-owner is reported as 404 so cart ids cannot be enumerated (mirrors order-service).
 */
class CartApplicationServiceTest {

  @Test
  void get_current_cart_resolves_the_callers_own_cart_server_side_by_subject() {
    RecordingCartRepository repository = repository();
    CartApplicationService service = service(repository);

    CartResult result = service.getCurrentCart(principal("alice", "cart:read"));

    assertThat(result.cart().id()).isEqualTo(new CartId("alice-cart"));
    assertThat(result.cart().ownerSub()).isEqualTo("alice");
    assertThat(result.traces())
        .extracting(DecisionTrace::gate)
        .containsExactly("scope", "resource");
    DecisionTrace ownerTrace = result.traces().get(1);
    assertThat(ownerTrace.allowed()).isTrue();
    assertThat(ownerTrace.reason()).isEqualTo("owner_match");
    assertThat(ownerTrace.evidence()).containsEntry("resource", "cart:alice-cart");
  }

  @Test
  void alice_with_scope_cannot_read_bob_cart_and_gets_not_found() {
    RecordingCartRepository repository = repository();
    CartApplicationService service = service(repository);

    assertThatThrownBy(() -> service.getCart(principal("alice", "cart:read"), new CartId("bob-cart")))
        .isInstanceOf(CartNotFoundException.class)
        .hasMessageContaining("cart not found: bob-cart");
  }

  @Test
  void get_cart_for_missing_id_is_not_found() {
    RecordingCartRepository repository = repository();
    CartApplicationService service = service(repository);

    assertThatThrownBy(() -> service.getCart(principal("alice", "cart:read"), new CartId("no-such-cart")))
        .isInstanceOf(CartNotFoundException.class)
        .hasMessageContaining("cart not found: no-such-cart");
  }

  @Test
  void get_cart_bounds_a_hostile_cart_id_before_it_reaches_the_not_found_message() {
    CartApplicationService service = service(repository());
    // A caller-supplied path id carrying CR/LF and unbounded length: it is echoed into the 404
    // detail and the WARN log line, so it must be sanitized (no forged log lines, bounded reflection).
    String hostile = "x".repeat(40) + "\r\n2026-07-05 WARN forged-log-line";

    assertThatThrownBy(() -> service.getCart(principal("alice", "cart:read"), new CartId(hostile)))
        .isInstanceOf(CartNotFoundException.class)
        .hasMessageNotContaining("\n")
        .hasMessageNotContaining("\r")
        .hasMessageNotContaining("forged-log-line")
        .hasMessageContaining("cart not found: " + "x".repeat(32) + "...");
  }

  @Test
  void add_item_bounds_a_hostile_product_id_before_it_reaches_the_not_in_catalog_message() {
    RecordingCartRepository repository = new RecordingCartRepository(List.of());
    CartApplicationService service = new CartApplicationService(
        repository, new com.example.commerce.security.ScopeAuthorizer(),
        productId -> Optional.empty(), () -> new CartId("server-generated-cart"));
    String hostile = "y".repeat(40) + "\r\n2026-07-05 WARN forged-log-line";

    assertThatThrownBy(() -> service.addItem(
        principal("alice", "cart:write"), new AddItemCommand(new ProductId(hostile), new Quantity(1))))
        .isInstanceOf(ProductNotInCatalogException.class)
        .hasMessageNotContaining("\n")
        .hasMessageNotContaining("\r")
        .hasMessageNotContaining("forged-log-line")
        .hasMessageContaining("product not found: " + "y".repeat(32) + "...");
  }

  @Test
  void get_current_cart_without_read_scope_denies_before_the_repository_lookup() {
    RecordingCartRepository repository = repository();
    CartApplicationService service = service(repository);

    assertThatThrownBy(() -> service.getCurrentCart(principal("alice")))
        .isInstanceOf(AuthorizationDeniedException.class)
        .hasMessageContaining("missing required scope cart:read")
        .extracting("trace")
        .satisfies(trace -> {
          DecisionTrace decision = (DecisionTrace) trace;
          assertThat(decision.gate()).isEqualTo("scope");
          assertThat(decision.allowed()).isFalse();
          assertThat(decision.reason()).isEqualTo("scope_missing");
        });
    assertThat(repository.findByOwnerSubCalls()).isZero();
  }

  @Test
  void add_item_without_write_scope_denies_before_the_repository_lookup_and_save() {
    RecordingCartRepository repository = repository();
    CartApplicationService service = service(repository);

    assertThatThrownBy(() -> service.addItem(principal("alice"), addItemCommand()))
        .isInstanceOf(AuthorizationDeniedException.class)
        .hasMessageContaining("missing required scope cart:write");

    assertThat(repository.findByOwnerSubCalls()).isZero();
    assertThat(repository.saveCount()).isZero();
    assertThat(repository.findById(new CartId("alice-cart")).orElseThrow().items()).isEmpty();
  }

  @Test
  void first_add_for_user_without_cart_sets_owner_to_the_authenticated_subject_then_saves() {
    RecordingCartRepository repository = new RecordingCartRepository(List.of());
    CartApplicationService service = service(repository, () -> new CartId("generated-cart"));

    CartResult result = service.addItem(principal("carol", "cart:write"), addItemCommand());

    assertThat(result.cart().id()).isEqualTo(new CartId("generated-cart"));
    assertThat(result.cart().ownerSub()).isEqualTo("carol");
    assertThat(result.cart().items()).hasSize(1);
    assertThat(result.traces())
        .extracting(DecisionTrace::gate)
        .containsExactly("scope", "resource");
    assertThat(result.traces().get(1).reason()).isEqualTo("owner_match");
    assertThat(repository.saveCount()).isEqualTo(1);
    assertThat(repository.findByOwnerSub("carol")).isPresent();
  }

  @Test
  void first_add_mints_a_thirteen_char_tsid_style_cart_id_from_the_injected_supplier() {
    RecordingCartRepository repository = new RecordingCartRepository(List.of());
    // Stand-in for TsidGenerator.newId(): a fixed-width 13-char Crockford base32 string.
    CartApplicationService service = service(repository, () -> new CartId("0ABCDEFGHJKMN"));

    CartResult result = service.addItem(principal("carol", "cart:write"), addItemCommand());

    assertThat(result.cart().id().value()).hasSize(13);
    assertThat(result.cart().id()).isEqualTo(new CartId("0ABCDEFGHJKMN"));
    assertThat(repository.findByOwnerSub("carol")).isPresent();
  }

  @Test
  void first_add_re_resolves_existing_cart_when_concurrent_create_raises_duplicate_key() {
    // First save throws DuplicateKeyException (a concurrent first-add won the owner_sub unique);
    // the service must fall through, re-read the existing cart, and add to it.
    Cart concurrentlyCreated = new Cart(new CartId("existing-cart"), "carol", List.of());
    DuplicateKeyOnFirstSaveRepository repository =
        new DuplicateKeyOnFirstSaveRepository(concurrentlyCreated);
    CartApplicationService service = service(repository, () -> new CartId("generated-cart"));

    CartResult result = service.addItem(principal("carol", "cart:write"), addItemCommand());

    // Ends up on the concurrently-created cart, not the discarded generated id.
    assertThat(result.cart().id()).isEqualTo(new CartId("existing-cart"));
    assertThat(result.cart().items()).hasSize(1);
    // Two save attempts: the failed create, then the successful add to the existing cart.
    assertThat(repository.saveAttempts()).isEqualTo(2);
    assertThat(result.traces().get(1).evidence()).containsEntry("resource", "cart:existing-cart");
  }

  @Test
  void first_add_create_path_ignores_attacker_chosen_cart_ids_by_only_accepting_add_item_command() {
    RecordingCartRepository repository = new RecordingCartRepository(List.of());
    CartApplicationService service = service(repository, () -> new CartId("server-generated-cart"));

    CartResult result = service.addItem(
        principal("alice", "cart:write"),
        new AddItemCommand(new ProductId("bob-cart"), new Quantity(1)));

    // The server-generated id is used; the attacker-chosen "bob-cart" is only a product id.
    assertThat(result.cart().id()).isEqualTo(new CartId("server-generated-cart"));
    assertThat(result.cart().ownerSub()).isEqualTo("alice");
  }

  @Test
  void remove_item_without_write_scope_denies_before_the_repository_lookup_and_save() {
    RecordingCartRepository repository = repositoryWithAliceItem();
    CartApplicationService service = service(repository);

    assertThatThrownBy(() -> service.removeItem(principal("alice"), new ProductId("sku-1")))
        .isInstanceOf(AuthorizationDeniedException.class)
        .hasMessageContaining("missing required scope cart:write");

    assertThat(repository.findByOwnerSubCalls()).isZero();
    assertThat(repository.saveCount()).isZero();
    assertThat(repository.findById(new CartId("alice-cart")).orElseThrow().items()).hasSize(1);
  }

  @Test
  void remove_item_from_the_callers_own_cart_saves() {
    RecordingCartRepository repository = repositoryWithAliceItem();
    CartApplicationService service = service(repository);

    CartResult result = service.removeItem(principal("alice", "cart:write"), new ProductId("sku-1"));

    assertThat(result.cart().items()).isEmpty();
    assertThat(result.traces()).extracting(DecisionTrace::gate).containsExactly("scope", "resource");
    assertThat(repository.saveCount()).isEqualTo(1);
    assertThat(repository.findById(new CartId("alice-cart")).orElseThrow().items()).isEmpty();
  }

  @Test
  void snapshot_for_checkout_requires_service_read_scope_before_repository_lookup() {
    RecordingCartRepository repository = repositoryWithAliceItem();
    CartApplicationService service = service(repository);

    assertThatThrownBy(() -> service.snapshotForCheckout(
            servicePrincipal("order-service", "carts:write"), "alice"))
        .isInstanceOf(AuthorizationDeniedException.class)
        .hasMessageContaining("missing required service scope carts:read");

    assertThat(repository.findByOwnerSubCalls()).isZero();
  }

  @Test
  void snapshot_for_checkout_returns_the_subject_cart_for_authorized_service() {
    RecordingCartRepository repository = repositoryWithAliceItem();
    CartApplicationService service = service(repository);

    Cart cart = service.snapshotForCheckout(servicePrincipal("order-service", "carts:read"), "alice");

    assertThat(cart.id()).isEqualTo(new CartId("alice-cart"));
    assertThat(cart.items()).hasSize(1);
  }

  @Test
  void clear_after_checkout_requires_service_write_scope_before_repository_lookup() {
    RecordingCartRepository repository = repositoryWithAliceItem();
    CartApplicationService service = service(repository);

    assertThatThrownBy(() -> service.clearAfterCheckout(
            servicePrincipal("order-service", "carts:read"), "alice", new CartId("alice-cart")))
        .isInstanceOf(AuthorizationDeniedException.class)
        .hasMessageContaining("missing required service scope carts:write");

    assertThat(repository.findByOwnerSubCalls()).isZero();
    assertThat(repository.saveCount()).isZero();
  }

  @Test
  void clear_after_checkout_clears_the_matching_current_cart() {
    RecordingCartRepository repository = repositoryWithAliceItem();
    CartApplicationService service = service(repository);

    service.clearAfterCheckout(
        servicePrincipal("order-service", "carts:read", "carts:write"), "alice", new CartId("alice-cart"));

    assertThat(repository.saveCount()).isEqualTo(1);
    assertThat(repository.findById(new CartId("alice-cart")).orElseThrow().items()).isEmpty();
  }

  @Test
  void clear_after_checkout_refuses_to_clear_a_different_current_cart_id() {
    RecordingCartRepository repository = repositoryWithAliceItem();
    CartApplicationService service = service(repository);

    assertThatThrownBy(() -> service.clearAfterCheckout(
            servicePrincipal("order-service", "carts:read", "carts:write"), "alice", new CartId("stale-cart")))
        .isInstanceOf(CartNotFoundException.class);

    assertThat(repository.saveCount()).isZero();
    assertThat(repository.findById(new CartId("alice-cart")).orElseThrow().items()).hasSize(1);
  }

  @Test
  void add_item_prices_from_the_catalog_not_the_caller() {
    RecordingCartRepository repository = new RecordingCartRepository(List.of());
    CartApplicationService service = new CartApplicationService(
        repository, new com.example.commerce.security.ScopeAuthorizer(),
        productId -> Optional.of(Money.usd("7.25")), () -> new CartId("server-generated-cart"));

    CartResult result = service.addItem(
        principal("alice", "cart:write"), new AddItemCommand(new ProductId("sku-1"), new Quantity(1)));

    // The stored price is the catalog's, resolved server-side — the caller never supplies it.
    assertThat(result.cart().items()).singleElement()
        .satisfies(item -> assertThat(item.unitPrice()).isEqualTo(Money.usd("7.25")));
  }

  @Test
  void add_item_denies_a_product_the_catalog_does_not_carry() {
    RecordingCartRepository repository = new RecordingCartRepository(List.of());
    CartApplicationService service = new CartApplicationService(
        repository, new com.example.commerce.security.ScopeAuthorizer(),
        productId -> Optional.empty(), () -> new CartId("server-generated-cart"));

    assertThatThrownBy(() -> service.addItem(
        principal("alice", "cart:write"), new AddItemCommand(new ProductId("ghost"), new Quantity(1))))
        .isInstanceOf(ProductNotInCatalogException.class);
    assertThat(repository.saveCount()).isZero();
  }

  private static CartApplicationService service(CartRepository repository) {
    return service(repository, () -> new CartId("generated-cart"));
  }

  private static CartApplicationService service(
      CartRepository repository, Supplier<CartId> cartIdGenerator) {
    return new CartApplicationService(
        repository, new com.example.commerce.security.ScopeAuthorizer(), fixedCatalog(), cartIdGenerator);
  }

  // Fake catalog: every product resolves to a fixed server-side price, so add-to-cart tests exercise
  // the authoritative-price path (price comes from the catalog, never the caller) without a live
  // catalog-service.
  private static ProductCatalog fixedCatalog() {
    return productId -> Optional.of(Money.usd("12.50"));
  }

  private static CommercePrincipal principal(String subject, String... scopes) {
    return new CommercePrincipal(subject, Set.of(scopes), "fingerprint-" + subject);
  }

  private static ServicePrincipal servicePrincipal(String clientId, String... scopes) {
    return new ServicePrincipal(clientId, Set.of(scopes), "fingerprint-" + clientId);
  }

  private static AddItemCommand addItemCommand() {
    return new AddItemCommand(new ProductId("sku-1"), new Quantity(1));
  }

  private static RecordingCartRepository repository() {
    return new RecordingCartRepository(List.of(
        new Cart(new CartId("alice-cart"), "alice", List.of()),
        new Cart(new CartId("bob-cart"), "bob", List.of())));
  }

  private static RecordingCartRepository repositoryWithAliceItem() {
    Cart aliceCart = new Cart(new CartId("alice-cart"), "alice", List.of());
    aliceCart.addItem(new ProductId("sku-1"), new Quantity(1), Money.usd("12.50"));
    return new RecordingCartRepository(List.of(
        aliceCart,
        new Cart(new CartId("bob-cart"), "bob", List.of())));
  }

  private static final class RecordingCartRepository implements CartRepository {

    private final Map<CartId, Cart> carts = new HashMap<>();
    private int saveCount;
    private int findByOwnerSubCalls;

    private RecordingCartRepository(List<Cart> initialCarts) {
      initialCarts.forEach(cart -> carts.put(cart.id(), copy(cart)));
    }

    @Override
    public Optional<Cart> findById(CartId cartId) {
      return Optional.ofNullable(carts.get(cartId)).map(RecordingCartRepository::copy);
    }

    @Override
    public Optional<Cart> findByOwnerSub(String ownerSub) {
      findByOwnerSubCalls++;
      return carts.values().stream()
          .filter(cart -> cart.ownerSub().equals(ownerSub))
          .findFirst()
          .map(RecordingCartRepository::copy);
    }

    @Override
    public Cart save(Cart cart) {
      saveCount++;
      carts.put(cart.id(), copy(cart));
      return copy(cart);
    }

    int saveCount() {
      return saveCount;
    }

    int findByOwnerSubCalls() {
      return findByOwnerSubCalls;
    }

    private static Cart copy(Cart cart) {
      // Defensive snapshot that preserves the optimistic-lock version, so this fake round-trips
      // @Version the way the Postgres repository does.
      return cart.copy();
    }
  }

  /**
   * Simulates the concurrent-first-add race: {@code findByOwnerSub} is empty until a save is
   * attempted, the first {@code save} throws {@link DuplicateKeyException} (a competing thread already
   * created the owner's cart on the {@code owner_sub} unique), and from then on the
   * concurrently-created cart is visible so the service can re-resolve and add to it.
   */
  private static final class DuplicateKeyOnFirstSaveRepository implements CartRepository {

    private final Cart concurrentlyCreated;
    private boolean firstSaveAttempted;
    private @org.jspecify.annotations.Nullable Cart stored;
    private int saveAttempts;

    private DuplicateKeyOnFirstSaveRepository(Cart concurrentlyCreated) {
      this.concurrentlyCreated = concurrentlyCreated;
    }

    @Override
    public Optional<Cart> findById(CartId cartId) {
      return Optional.ofNullable(stored).filter(cart -> cart.id().equals(cartId)).map(this::copy);
    }

    @Override
    public Optional<Cart> findByOwnerSub(String ownerSub) {
      return Optional.ofNullable(stored)
          .filter(cart -> cart.ownerSub().equals(ownerSub))
          .map(this::copy);
    }

    @Override
    public Cart save(Cart cart) {
      saveAttempts++;
      if (!firstSaveAttempted) {
        firstSaveAttempted = true;
        // The competing create becomes visible exactly as it would after the unique violation.
        stored = copy(concurrentlyCreated);
        throw new DuplicateKeyException("owner_sub unique violation");
      }
      stored = copy(cart);
      return copy(cart);
    }

    int saveAttempts() {
      return saveAttempts;
    }

    private Cart copy(Cart cart) {
      // Defensive snapshot that preserves the optimistic-lock version (see RecordingCartRepository).
      return cart.copy();
    }
  }
}
