package com.example.commerce.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.commerce.order.domain.CartId;
import com.example.commerce.order.domain.IdempotencyKey;
import com.example.commerce.order.domain.Money;
import com.example.commerce.order.domain.Order;
import com.example.commerce.order.domain.OrderId;
import com.example.commerce.order.domain.OrderLine;
import com.example.commerce.order.domain.OrderRepository;
import com.example.commerce.order.domain.OrderStatus;
import com.example.commerce.order.domain.ProductId;
import com.example.commerce.security.AuthorizationDeniedException;
import com.example.commerce.security.CommercePrincipal;
import com.example.commerce.security.ScopeAuthorizer;
import com.example.commerce.web.pagination.CursorPaginator;
import com.example.commerce.web.pagination.Page;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class OrderApplicationServiceTest {

  private static final Instant NOW = Instant.parse("2026-06-20T00:00:00Z");

  @Test
  void checkout_without_write_scope_denies_before_cart_lookup_or_payment() {
    RecordingCartLookup cartLookup = cartLookup();
    RecordingPaymentClient paymentClient = new RecordingPaymentClient();
    RecordingOrderRepository orderRepository = new RecordingOrderRepository(List.of());
    OrderApplicationService service = service(orderRepository, cartLookup, paymentClient);

    assertThatThrownBy(() -> service.checkout(
            principal("alice", "orders:read"),
            checkoutCommand(),
            new IdempotencyKey("key-1")))
        .isInstanceOf(AuthorizationDeniedException.class)
        .hasMessageContaining("missing required scope orders:write");

    assertThat(cartLookup.requests()).isEmpty();
    assertThat(paymentClient.commands()).isEmpty();
    assertThat(orderRepository.saveCount()).isZero();
  }

  @Test
  void checkout_resolves_current_user_cart_server_side_before_payment() {
    RecordingIdempotencyRepository idempotencyRepository = new RecordingIdempotencyRepository();
    RecordingPaymentClient paymentClient = new RecordingPaymentClient(idempotencyRepository);
    RecordingOrderRepository orderRepository = new RecordingOrderRepository(List.of());
    RecordingCartLookup cartLookup = cartLookup();
    OrderApplicationService service = service(
        orderRepository, cartLookup, idempotencyRepository, paymentClient);

    OrderResult result = service.checkout(
        principal("alice", "orders:write"),
        checkoutCommand(),
        new IdempotencyKey("key-1"));

    assertThat(result.order().id()).isEqualTo(new OrderId("generated-order"));
    assertThat(result.order().sourceCartId()).isEqualTo(new CartId("alice-cart"));
    // The cart is resolved by the authenticated subject (never a client-supplied cart id), so the
    // by-subject lookup is itself the cart authorization: the caller can only load their own cart.
    assertThat(paymentClient.commands())
        .extracting(PaymentAuthorizationCommand::cartId)
        .containsExactly(new CartId("alice-cart"));
    assertThat(paymentClient.idempotencyWasClaimedBeforePayment()).isTrue();
    assertThat(cartLookup.clears()).containsExactly("alice:alice-cart");
  }

  @Test
  void checkout_rejects_when_no_cart_resolves_for_the_caller_and_does_not_persist() {
    // The cart is resolved by subject; if the caller has no current cart, checkout fails before
    // payment and no order row is committed. The by-subject resolution is itself the cart
    // authorization.
    RecordingPaymentClient paymentClient = new RecordingPaymentClient();
    RecordingOrderRepository orderRepository = new RecordingOrderRepository(List.of());
    CartLookup emptyCartLookup = subject -> Optional.empty();
    OrderApplicationService service = service(orderRepository, emptyCartLookup, paymentClient);

    assertThatThrownBy(() -> service.checkout(
            principal("alice", "orders:write"),
            checkoutCommand(),
            new IdempotencyKey("key-1")))
        .isInstanceOf(OrderNotFoundException.class)
        .hasMessageContaining("cart not found for current user");

    assertThat(paymentClient.commands()).isEmpty();
    assertThat(orderRepository.saveCount()).isZero();
  }

  @Test
  void checkout_claims_idempotency_before_payment() {
    RecordingIdempotencyRepository idempotencyRepository = new RecordingIdempotencyRepository();
    RecordingPaymentClient paymentClient = new RecordingPaymentClient(idempotencyRepository);
    OrderApplicationService service = service(
        new RecordingOrderRepository(List.of()),
        cartLookup(),
        idempotencyRepository,
        paymentClient);

    service.checkout(principal("alice", "orders:write"), checkoutCommand(), new IdempotencyKey("key-1"));

    assertThat(idempotencyRepository.claimCount()).isEqualTo(1);
    assertThat(paymentClient.idempotencyWasClaimedBeforePayment()).isTrue();
  }

  @Test
  void checkout_does_not_call_payment_when_idempotency_claim_fails() {
    RecordingPaymentClient paymentClient = new RecordingPaymentClient();
    OrderApplicationService service = service(
        new RecordingOrderRepository(List.of()),
        cartLookup(),
        new FailingIdempotencyRepository(),
        paymentClient);

    assertThatThrownBy(() -> service.checkout(
            principal("alice", "orders:write"),
            checkoutCommand(),
            new IdempotencyKey("key-1")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("idempotency unavailable");

    assertThat(paymentClient.commands()).isEmpty();
  }

  @Test
  void idempotent_replay_returns_same_order_without_double_authorizing_payment() {
    RecordingPaymentClient paymentClient = new RecordingPaymentClient();
    RecordingCartLookup cartLookup = cartLookup();
    OrderApplicationService service = service(
        new RecordingOrderRepository(List.of()),
        cartLookup,
        paymentClient);
    CommercePrincipal principal = principal("alice", "orders:write");
    IdempotencyKey key = new IdempotencyKey("key-1");

    OrderResult first = service.checkout(principal, checkoutCommand(), key);
    OrderResult replay = service.checkout(principal, checkoutCommand(), key);

    assertThat(replay.order().id()).isEqualTo(first.order().id());
    assertThat(paymentClient.commands()).hasSize(1);
    assertThat(cartLookup.clears()).containsExactly("alice:alice-cart", "alice:alice-cart");
  }

  @Test
  void idempotent_replay_returns_existing_order_without_requiring_consumed_cart_snapshot() {
    RecordingIdempotencyRepository idempotencyRepository = new RecordingIdempotencyRepository();
    IdempotencyKey key = new IdempotencyKey("key-1");
    Order existingOrder = aliceOrderWithId("reserved-order");
    String fingerprint = checkoutCommand().requestFingerprint(
        new CartSnapshot(existingOrder.sourceCartId(), existingOrder.lines()));
    idempotencyRepository.claim(
        "alice", key, fingerprint, existingOrder.id(), new CartSnapshot(existingOrder.sourceCartId(), existingOrder.lines()));
    idempotencyRepository.linkOrder("alice", key, existingOrder.id());
    RecordingCartLookup cartLookup = new RecordingCartLookup(Map.of());
    OrderApplicationService service = service(
        new RecordingOrderRepository(List.of(existingOrder)),
        cartLookup,
        idempotencyRepository,
        new RecordingPaymentClient());

    OrderResult replay = service.checkout(principal("alice", "orders:write"), checkoutCommand(), key);

    assertThat(replay.order().id()).isEqualTo(existingOrder.id());
    assertThat(cartLookup.requests()).isEmpty();
    assertThat(cartLookup.clears()).containsExactly("alice:alice-cart");
  }

  @Test
  void lost_idempotency_claim_replays_existing_order_and_clears_cart() {
    CheckoutCommand command = checkoutCommand();
    IdempotencyKey key = new IdempotencyKey("key-1");
    RecordingCartLookup cartLookup = cartLookup();
    CartSnapshot cart = cartLookup.findCurrentCartForSubject("alice").orElseThrow();
    Order existingOrder = Order.confirmed(
        new OrderId("reserved-order"),
        "alice",
        cart.id(),
        cart.lines(),
        cart.total(),
        "auth-reserved-order",
        NOW);
    IdempotencyRecord existingRecord = new IdempotencyRecord(
        "alice", key, command.requestFingerprint(cart), existingOrder.id(), cart);
    RecordingPaymentClient paymentClient = new RecordingPaymentClient();
    OrderApplicationService service = service(
        new RecordingOrderRepository(List.of(existingOrder)),
        cartLookup,
        new ClaimLostAfterCartIdempotencyRepository(existingRecord),
        paymentClient);

    OrderResult replay = service.checkout(principal("alice", "orders:write"), command, key);

    assertThat(replay.order().id()).isEqualTo(existingOrder.id());
    assertThat(paymentClient.commands()).isEmpty();
    assertThat(cartLookup.clears()).containsExactly("alice:alice-cart");
  }

  @Test
  void idempotent_replay_recovers_missing_order_with_reserved_order_id() {
    RecordingIdempotencyRepository idempotencyRepository = new RecordingIdempotencyRepository();
    RecordingPaymentClient paymentClient = new RecordingPaymentClient();
    RecordingOrderRepository orderRepository = new RecordingOrderRepository(List.of());
    CheckoutCommand command = checkoutCommand();
    IdempotencyKey key = new IdempotencyKey("key-1");
    OrderId reservedOrderId = new OrderId("reserved-order");
    CartSnapshot cart = cartLookup().findCurrentCartForSubject("alice").orElseThrow();
    idempotencyRepository.claim("alice", key, command.requestFingerprint(cart), reservedOrderId, cart);
    RecordingCartLookup cartLookup = new RecordingCartLookup(Map.of());
    OrderApplicationService service = service(
        orderRepository,
        cartLookup,
        idempotencyRepository,
        paymentClient);

    OrderResult recovered = service.checkout(principal("alice", "orders:write"), command, key);

    assertThat(recovered.order().id()).isEqualTo(reservedOrderId);
    assertThat(orderRepository.findById(reservedOrderId)).isPresent();
    assertThat(paymentClient.commands())
        .extracting(PaymentAuthorizationCommand::orderId)
        .containsExactly(reservedOrderId);
    assertThat(cartLookup.requests()).isEmpty();
  }

  @Test
  void idempotency_collision_rejects_before_second_payment_call() {
    RecordingPaymentClient paymentClient = new RecordingPaymentClient();
    OrderApplicationService service = service(
        new RecordingOrderRepository(List.of()),
        cartLookup(),
        paymentClient);
    CommercePrincipal principal = principal("alice", "orders:write");
    IdempotencyKey key = new IdempotencyKey("key-1");

    service.checkout(principal, checkoutCommand(), key);

    assertThatThrownBy(() -> service.checkout(
            principal,
            new CheckoutCommand("pm-card-2", "94105"),
            key))
        .isInstanceOf(IdempotencyConflictException.class)
        .hasMessageContaining("different request");
    assertThat(paymentClient.commands()).hasSize(1);
  }

  @Test
  void read_requires_read_scope_before_owner_check() {
    OrderApplicationService service = service(
        new RecordingOrderRepository(List.of(aliceOrder())),
        cartLookup(),
        new RecordingPaymentClient());

    assertThatThrownBy(() -> service.getOrder(principal("alice", "orders:write"), new OrderId("alice-order")))
        .isInstanceOf(AuthorizationDeniedException.class)
        .hasMessageContaining("missing required scope orders:read");
  }

  @Test
  void list_orders_returns_only_the_callers_own_orders() {
    // Order history is an identity-scoped self-list: order ownership is intrinsic (server-set
    // owner_sub), so the list is the caller's own rows, selected by owner_sub == the authenticated
    // subject. bob's order is never considered.
    RecordingOrderRepository orderRepository = new RecordingOrderRepository(List.of(
        aliceOrder(),
        Order.confirmed(
            new OrderId("bob-order"), "bob", new CartId("bob-cart"),
            List.of(new OrderLine(new ProductId("starter-mug"), 1, Money.usd("12.50"))),
            Money.usd("12.50"), "auth-bob-order", NOW)));
    OrderApplicationService service = service(
        orderRepository, cartLookup(), new RecordingPaymentClient());

    Page<OrderResult> page = service.listOrders(principal("alice", "orders:read"), 10, null);

    assertThat(page.items())
        .extracting(result -> result.order().id())
        .containsExactly(new OrderId("alice-order"));
    assertThat(page.nextCursor()).isNull();
  }

  @Test
  void list_orders_keyset_paginates_by_id_desc() {
    // Three orders owned by alice, pageSize=2 → the two newest ids DESC plus a cursor keyed on the
    // last returned id; the second page returns the oldest with a null cursor. The domain owns the
    // id-DESC recency order.
    RecordingOrderRepository orderRepository = new RecordingOrderRepository(List.of(
        aliceOrderWithId("alice-03"), aliceOrderWithId("alice-02"), aliceOrderWithId("alice-01")));
    OrderApplicationService service = service(
        orderRepository, cartLookup(), new RecordingPaymentClient());

    Page<OrderResult> first = service.listOrders(principal("alice", "orders:read"), 2, null);
    assertThat(first.items())
        .extracting(result -> result.order().id())
        .containsExactly(new OrderId("alice-03"), new OrderId("alice-02"));
    assertThat(first.nextCursor()).isNotNull();
    assertThat(CursorPaginator.decodeCursor(first.nextCursor())).isEqualTo("alice-02");

    Page<OrderResult> second =
        service.listOrders(principal("alice", "orders:read"), 2, first.nextCursor());
    assertThat(second.items())
        .extracting(result -> result.order().id())
        .containsExactly(new OrderId("alice-01"));
    assertThat(second.nextCursor()).isNull();
  }

  @Test
  void list_orders_is_empty_when_caller_owns_none() {
    // The only stored order is bob's; alice owns nothing → empty page, null cursor.
    RecordingOrderRepository orderRepository = new RecordingOrderRepository(List.of(
        Order.confirmed(
            new OrderId("bob-order"), "bob", new CartId("bob-cart"),
            List.of(new OrderLine(new ProductId("starter-mug"), 1, Money.usd("12.50"))),
            Money.usd("12.50"), "auth-bob-order", NOW)));
    OrderApplicationService service = service(
        orderRepository, cartLookup(), new RecordingPaymentClient());

    Page<OrderResult> page = service.listOrders(principal("alice", "orders:read"), 10, null);

    assertThat(page.items()).isEmpty();
    assertThat(page.nextCursor()).isNull();
  }

  @Test
  void get_order_bounds_a_hostile_order_id_before_it_reaches_the_not_found_message() {
    // The path id is caller-supplied and echoed into the RFC 9457 detail and the log line, so it
    // must be sanitized the same way cart does: no CR/LF (log forging) and bounded length.
    OrderApplicationService service = service(
        new RecordingOrderRepository(List.of()), cartLookup(), new RecordingPaymentClient());
    String hostile = "x".repeat(40) + "\r\n2026-07-05 WARN forged-log-line";

    assertThatThrownBy(() -> service.getOrder(principal("alice", "orders:read"), new OrderId(hostile)))
        .isInstanceOf(OrderNotFoundException.class)
        .hasMessageNotContaining("\n")
        .hasMessageNotContaining("\r")
        .hasMessageNotContaining("forged-log-line")
        .hasMessageContaining("order not found: " + "x".repeat(32) + "...");
  }

  @Test
  void cancel_order_bounds_a_hostile_order_id_before_it_reaches_the_not_found_message() {
    OrderApplicationService service = service(
        new RecordingOrderRepository(List.of()), cartLookup(), new RecordingPaymentClient());
    String hostile = "z".repeat(40) + "\r\n2026-07-05 WARN forged-log-line";

    assertThatThrownBy(() -> service.cancelOrder(principal("alice", "orders:write"), new OrderId(hostile)))
        .isInstanceOf(OrderNotFoundException.class)
        .hasMessageNotContaining("\n")
        .hasMessageNotContaining("forged-log-line");
  }

  @Test
  void get_order_allows_the_owner() {
    RecordingOrderRepository orderRepository = new RecordingOrderRepository(List.of(aliceOrder()));
    OrderApplicationService service = service(
        orderRepository, cartLookup(), new RecordingPaymentClient());

    OrderResult read = service.getOrder(principal("alice", "orders:read"), new OrderId("alice-order"));

    assertThat(read.order().id()).isEqualTo(new OrderId("alice-order"));
  }

  @Test
  void get_order_hides_non_owned_order_as_not_found() {
    // A non-owner gets 404 (OrderNotFoundException), never a distinct 403, so order ids cannot be
    // enumerated. Ownership is an intrinsic data attribute checked against the authenticated subject.
    RecordingOrderRepository orderRepository = new RecordingOrderRepository(List.of(aliceOrder()));
    OrderApplicationService service = service(
        orderRepository, cartLookup(), new RecordingPaymentClient());

    assertThatThrownBy(() ->
            service.getOrder(principal("mallory", "orders:read"), new OrderId("alice-order")))
        .isInstanceOf(OrderNotFoundException.class);
  }

  @Test
  void cancel_order_allows_the_owner() {
    RecordingOrderRepository orderRepository = new RecordingOrderRepository(List.of(aliceOrder()));
    OrderApplicationService service = service(
        orderRepository,
        cartLookup(),
        new RecordingPaymentClient());

    OrderResult result = service.cancelOrder(principal("alice", "orders:write"), new OrderId("alice-order"));

    assertThat(result.order().status()).isEqualTo(OrderStatus.CANCELLED);
    assertThat(orderRepository.findById(new OrderId("alice-order")).orElseThrow().status())
        .isEqualTo(OrderStatus.CANCELLED);
  }

  @Test
  void cancel_order_hides_non_owned_order_as_not_found() {
    RecordingOrderRepository orderRepository = new RecordingOrderRepository(List.of(aliceOrder()));
    OrderApplicationService service = service(
        orderRepository,
        cartLookup(),
        new RecordingPaymentClient());

    assertThatThrownBy(() ->
            service.cancelOrder(principal("mallory", "orders:write"), new OrderId("alice-order")))
        .isInstanceOf(OrderNotFoundException.class);
    assertThat(orderRepository.findById(new OrderId("alice-order")).orElseThrow().status())
        .isEqualTo(OrderStatus.CONFIRMED);
  }

  private static OrderApplicationService service(
      OrderRepository orderRepository,
      CartLookup cartLookup,
      PaymentClient paymentClient) {
    return service(
        orderRepository,
        cartLookup,
        new RecordingIdempotencyRepository(),
        paymentClient);
  }

  private static OrderApplicationService service(
      OrderRepository orderRepository,
      CartLookup cartLookup,
      IdempotencyRepository idempotencyRepository,
      PaymentClient paymentClient) {
    return new OrderApplicationService(
        orderRepository,
        cartLookup,
        idempotencyRepository,
        new OrderCheckoutPersistence(orderRepository, idempotencyRepository),
        paymentClient,
        new ScopeAuthorizer(),
        new CursorPaginator(20, 100),
        () -> new OrderId("generated-order"),
        Clock.fixed(NOW, ZoneOffset.UTC));
  }

  private static CheckoutCommand checkoutCommand() {
    return new CheckoutCommand("pm-card-1", "94105");
  }

  private static CommercePrincipal principal(String subject, String... scopes) {
    return new CommercePrincipal(subject, Set.of(scopes), "fingerprint-" + subject);
  }

  private static RecordingCartLookup cartLookup() {
    return new RecordingCartLookup(Map.of(
        "alice", new CartSnapshot(new CartId("alice-cart"), List.of(
            new OrderLine(new ProductId("starter-mug"), 2, Money.usd("12.50"))))));
  }

  private static Order aliceOrder() {
    return aliceOrderWithId("alice-order");
  }

  private static Order aliceOrderWithId(String id) {
    return Order.confirmed(
        new OrderId(id),
        "alice",
        new CartId("alice-cart"),
        List.of(new OrderLine(new ProductId("starter-mug"), 1, Money.usd("12.50"))),
        Money.usd("12.50"),
        "auth-" + id,
        NOW);
  }

  private static final class RecordingCartLookup implements CartLookup {

    private final Map<String, CartSnapshot> cartsBySubject;
    private final List<String> requests = new ArrayList<>();
    private final List<String> clears = new ArrayList<>();

    private RecordingCartLookup(Map<String, CartSnapshot> cartsBySubject) {
      this.cartsBySubject = Map.copyOf(cartsBySubject);
    }

    @Override
    public Optional<CartSnapshot> findCurrentCartForSubject(String subject) {
      requests.add(subject);
      return Optional.ofNullable(cartsBySubject.get(subject));
    }

    @Override
    public void clearCurrentCartForSubject(String subject, CartId cartId) {
      clears.add(subject + ":" + cartId.value());
    }

    List<String> requests() {
      return List.copyOf(requests);
    }

    List<String> clears() {
      return List.copyOf(clears);
    }
  }

  private static final class RecordingIdempotencyRepository implements IdempotencyRepository {

    private final Map<String, IdempotencyRecord> records = new LinkedHashMap<>();
    private int claimCount;
    private int linkCount;

    @Override
    public Optional<IdempotencyRecord> find(String subject, IdempotencyKey key) {
      return Optional.ofNullable(records.get(subject + ":" + key.value()));
    }

    @Override
    public boolean claim(
        String subject,
        IdempotencyKey key,
        String requestFingerprint,
        OrderId reservedOrderId,
        CartSnapshot cartSnapshot) {
      String mapKey = subject + ":" + key.value();
      if (records.containsKey(mapKey)) {
        return false;
      }
      claimCount++;
      records.put(mapKey, new IdempotencyRecord(subject, key, requestFingerprint, reservedOrderId, cartSnapshot));
      return true;
    }

    @Override
    public void linkOrder(String subject, IdempotencyKey key, OrderId orderId) {
      String mapKey = subject + ":" + key.value();
      IdempotencyRecord existing = records.get(mapKey);
      if (existing == null) {
        throw new IllegalStateException("idempotency record not claimed");
      }
      linkCount++;
      if (!existing.orderId().equals(orderId)) {
        throw new IllegalStateException("idempotency record linked to a different order");
      }
      records.put(mapKey, new IdempotencyRecord(
          subject, key, existing.requestFingerprint(), orderId, existing.cartSnapshot()));
    }

    int claimCount() {
      return claimCount;
    }

    int linkCount() {
      return linkCount;
    }
  }

  private static final class FailingIdempotencyRepository implements IdempotencyRepository {

    @Override
    public Optional<IdempotencyRecord> find(String subject, IdempotencyKey key) {
      return Optional.empty();
    }

    @Override
    public boolean claim(
        String subject,
        IdempotencyKey key,
        String requestFingerprint,
        OrderId reservedOrderId,
        CartSnapshot cartSnapshot) {
      throw new IllegalStateException("idempotency unavailable");
    }

    @Override
    public void linkOrder(String subject, IdempotencyKey key, OrderId orderId) {
      throw new IllegalStateException("idempotency unavailable");
    }
  }

  private static final class ClaimLostAfterCartIdempotencyRepository implements IdempotencyRepository {

    private final IdempotencyRecord existingRecord;
    private boolean firstFind = true;

    private ClaimLostAfterCartIdempotencyRepository(IdempotencyRecord existingRecord) {
      this.existingRecord = existingRecord;
    }

    @Override
    public Optional<IdempotencyRecord> find(String subject, IdempotencyKey key) {
      if (firstFind) {
        firstFind = false;
        return Optional.empty();
      }
      return Optional.of(existingRecord);
    }

    @Override
    public boolean claim(
        String subject,
        IdempotencyKey key,
        String requestFingerprint,
        OrderId reservedOrderId,
        CartSnapshot cartSnapshot) {
      return false;
    }

    @Override
    public void linkOrder(String subject, IdempotencyKey key, OrderId orderId) {
      throw new AssertionError("replay path must not relink an already linked order");
    }
  }

  private static final class RecordingOrderRepository implements OrderRepository {

    private final Map<OrderId, Order> orders = new LinkedHashMap<>();
    private int saveCount;

    private RecordingOrderRepository(List<Order> initialOrders) {
      initialOrders.forEach(order -> orders.put(order.id(), order.copy()));
    }

    @Override
    public Optional<Order> findById(OrderId orderId) {
      return Optional.ofNullable(orders.get(orderId)).map(Order::copy);
    }

    @Override
    public List<Order> findPageByOwnerSub(String ownerSub, @Nullable String afterId, int limit) {
      return orders.values().stream()
          .filter(order -> order.ownerSub().equals(ownerSub))
          .filter(order -> afterId == null || order.id().value().compareTo(afterId) < 0)
          .sorted((left, right) -> right.id().value().compareTo(left.id().value()))
          .limit(limit)
          .map(Order::copy)
          .toList();
    }

    @Override
    public Order save(Order order) {
      saveCount++;
      orders.put(order.id(), order.copy());
      return order.copy();
    }

    int saveCount() {
      return saveCount;
    }
  }

  private static final class RecordingPaymentClient implements PaymentClient {

    private final List<PaymentAuthorizationCommand> commands = new ArrayList<>();
    private final RecordingIdempotencyRepository idempotencyRepository;
    private boolean idempotencyWasClaimedBeforePayment;

    private RecordingPaymentClient() {
      this(null);
    }

    private RecordingPaymentClient(RecordingIdempotencyRepository idempotencyRepository) {
      this.idempotencyRepository = idempotencyRepository;
    }

    @Override
    public PaymentAuthorization authorize(PaymentAuthorizationCommand command) {
      commands.add(command);
      if (idempotencyRepository != null) {
        idempotencyWasClaimedBeforePayment = idempotencyRepository.claimCount() > 0;
      }
      return new PaymentAuthorization("auth-" + command.orderId().value());
    }

    List<PaymentAuthorizationCommand> commands() {
      return List.copyOf(commands);
    }

    boolean idempotencyWasClaimedBeforePayment() {
      return idempotencyWasClaimedBeforePayment;
    }
  }
}
