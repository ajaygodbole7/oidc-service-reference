package com.example.commerce.order.service;

import com.example.commerce.order.domain.IdempotencyKey;
import com.example.commerce.order.domain.Order;
import com.example.commerce.order.domain.OrderId;
import com.example.commerce.order.domain.OrderRepository;
import com.example.commerce.security.CommercePrincipal;
import com.example.commerce.security.DecisionTrace;
import com.example.commerce.security.AuthorizationDeniedException;
import com.example.commerce.security.Permission;
import com.example.commerce.security.ResourceAuthorizer;
import com.example.commerce.security.ResourceRef;
import com.example.commerce.security.ScopeAuthorizer;
import com.example.commerce.security.SubjectRef;
import com.example.commerce.web.pagination.CursorPaginator;
import com.example.commerce.web.pagination.Page;
import com.example.commerce.web.tsid.TsidGenerator;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

public final class OrderApplicationService {

  private static final String ORDERS_READ = "orders:read";
  private static final String ORDERS_WRITE = "orders:write";
  private static final Permission CART_READ = new Permission("read");
  // Trace labels for the order owner-identity decision (gate 4 for orders is an ownership attribute
  // check, not a SpiceDB relationship: ownership is intrinsic to the order, so it is not materialized
  // in SpiceDB). Cart still uses SpiceDB (CART_READ) because cart ownership is dynamically provisioned.
  private static final Permission ORDER_READ = new Permission("read");
  private static final Permission ORDER_CANCEL = new Permission("cancel");

  private final OrderRepository orderRepository;
  private final CartLookup cartLookup;
  private final IdempotencyRepository idempotencyRepository;
  private final OrderCheckoutPersistence checkoutPersistence;
  private final PaymentClient paymentClient;
  private final ScopeAuthorizer scopeAuthorizer;
  private final ResourceAuthorizer resourceAuthorizer;
  private final CursorPaginator paginator;
  private final Supplier<OrderId> orderIdGenerator;
  private final Clock clock;

  public OrderApplicationService(
      OrderRepository orderRepository,
      CartLookup cartLookup,
      IdempotencyRepository idempotencyRepository,
      OrderCheckoutPersistence checkoutPersistence,
      PaymentClient paymentClient,
      ScopeAuthorizer scopeAuthorizer,
      ResourceAuthorizer resourceAuthorizer,
      CursorPaginator paginator,
      TsidGenerator tsidGenerator) {
    this(
        orderRepository,
        cartLookup,
        idempotencyRepository,
        checkoutPersistence,
        paymentClient,
        scopeAuthorizer,
        resourceAuthorizer,
        paginator,
        // Reserved up front by the recover-forward state machine; TSID is sortable and replaces UUID.
        () -> new OrderId(tsidGenerator.newId()),
        Clock.systemUTC());
  }

  public OrderApplicationService(
      OrderRepository orderRepository,
      CartLookup cartLookup,
      IdempotencyRepository idempotencyRepository,
      OrderCheckoutPersistence checkoutPersistence,
      PaymentClient paymentClient,
      ScopeAuthorizer scopeAuthorizer,
      ResourceAuthorizer resourceAuthorizer,
      CursorPaginator paginator,
      Supplier<OrderId> orderIdGenerator,
      Clock clock) {
    this.orderRepository = orderRepository;
    this.cartLookup = cartLookup;
    this.idempotencyRepository = idempotencyRepository;
    this.checkoutPersistence = checkoutPersistence;
    this.paymentClient = paymentClient;
    this.scopeAuthorizer = scopeAuthorizer;
    this.resourceAuthorizer = resourceAuthorizer;
    this.paginator = paginator;
    this.orderIdGenerator = orderIdGenerator;
    this.clock = clock;
  }

  public OrderResult checkout(
      CommercePrincipal principal, CheckoutCommand command, IdempotencyKey idempotencyKey) {
    List<DecisionTrace> traces = new ArrayList<>();
    traces.add(scopeAuthorizer.requireScope(principal, ORDERS_WRITE));

    CartSnapshot cart = cartLookup.findCurrentCartForSubject(principal.subject())
        .orElseThrow(() -> new OrderNotFoundException("cart not found for current user"));
    traces.add(resourceAuthorizer.requireAllowed(principal, cartResource(cart), CART_READ));

    String requestFingerprint = command.requestFingerprint(cart);
    OrderId orderId = orderIdGenerator.get();
    boolean claimed = idempotencyRepository.claim(
        principal.subject(), idempotencyKey, requestFingerprint, orderId);
    if (!claimed) {
      IdempotencyRecord existing = existingClaim(principal.subject(), idempotencyKey, requestFingerprint);
      return orderRepository.findById(existing.orderId())
          .map(order -> new OrderResult(order, List.copyOf(traces)))
          .orElseGet(() -> completeClaimedCheckout(
              principal, command, idempotencyKey, existing.orderId(), cart, traces));
    }

    return completeClaimedCheckout(principal, command, idempotencyKey, orderId, cart, traces);
  }

  private OrderResult completeClaimedCheckout(
      CommercePrincipal principal,
      CheckoutCommand command,
      IdempotencyKey idempotencyKey,
      OrderId orderId,
      CartSnapshot cart,
      List<DecisionTrace> traces) {
    PaymentAuthorization authorization = paymentClient.authorize(new PaymentAuthorizationCommand(
        orderId,
        principal.subject(),
        cart.id(),
        cart.total(),
        idempotencyKey,
        command.paymentMethodId()));
    Order order = Order.confirmed(
        orderId,
        principal.subject(),
        cart.id(),
        cart.lines(),
        cart.total(),
        authorization.authorizationId(),
        clock.instant());
    // Ownership is intrinsic: Order.confirmed sets owner_sub to the caller. There is no SpiceDB
    // owner relationship to write (and therefore no charged-but-orphaned-order window to guard).
    Order saved = checkoutPersistence.persistAndLink(principal.subject(), idempotencyKey, order);
    return new OrderResult(saved, List.copyOf(traces));
  }

  public OrderResult getOrder(CommercePrincipal principal, OrderId orderId) {
    DecisionTrace scopeTrace = scopeAuthorizer.requireScope(principal, ORDERS_READ);
    Order order = orderRepository.findById(orderId)
        .orElseThrow(() -> new OrderNotFoundException("order not found: " + orderId.value()));
    DecisionTrace ownerTrace = requireOwner(principal, order, ORDER_READ);
    return new OrderResult(order, List.of(scopeTrace, ownerTrace));
  }

  public Page<OrderResult> listOrders(
      CommercePrincipal principal, @Nullable Integer limit, @Nullable String cursor) {
    DecisionTrace scopeTrace = scopeAuthorizer.requireScope(principal, ORDERS_READ);
    int pageSize = paginator.resolveLimit(limit);
    String afterId = CursorPaginator.decodeCursor(cursor);
    // Order history is the caller's own orders. Ownership is intrinsic (server-set owner_sub), so
    // this is identity-scoped retrieval for the authenticated subject, authorized by the orders:read
    // scope - not a per-order SpiceDB grant. The subject comes from the validated token, never the
    // request, so this is a scoped read of the caller's own data, not a WHERE owner_id IDOR shortcut.
    List<Order> window = orderRepository.findPageByOwnerSub(principal.subject(), afterId, pageSize + 1);
    boolean hasMore = window.size() > pageSize;
    List<Order> pageRows = hasMore ? window.subList(0, pageSize) : window;
    DecisionTrace ownerTrace = ownerScopedListTrace(principal);
    List<OrderResult> items = pageRows.stream()
        .map(order -> new OrderResult(order, List.of(scopeTrace, ownerTrace)))
        .toList();
    String nextCursor = hasMore
        ? CursorPaginator.encodeCursor(pageRows.get(pageRows.size() - 1).id().value())
        : null;
    return new Page<>(List.copyOf(items), nextCursor);
  }

  public OrderResult cancelOrder(CommercePrincipal principal, OrderId orderId) {
    DecisionTrace scopeTrace = scopeAuthorizer.requireScope(principal, ORDERS_WRITE);
    Order order = orderRepository.findById(orderId)
        .orElseThrow(() -> new OrderNotFoundException("order not found: " + orderId.value()));
    DecisionTrace ownerTrace = requireOwner(principal, order, ORDER_CANCEL);
    try {
      order.cancel();
    } catch (IllegalStateException e) {
      throw new OrderAlreadyCancelledException("order already cancelled: " + orderId.value(), e);
    }
    orderRepository.save(order);
    return new OrderResult(order, List.of(scopeTrace, ownerTrace));
  }

  private static ResourceRef cartResource(CartSnapshot cart) {
    return new ResourceRef("cart", cart.id().value());
  }

  private static ResourceRef orderResource(OrderId orderId) {
    return new ResourceRef("order", orderId.value());
  }

  private IdempotencyRecord existingClaim(
      String subject, IdempotencyKey idempotencyKey, String requestFingerprint) {
    IdempotencyRecord existing = idempotencyRepository.find(subject, idempotencyKey)
        .orElseThrow(() -> new IllegalStateException("idempotency claim disappeared"));
    if (!existing.requestFingerprint().equals(requestFingerprint)) {
      throw new IdempotencyConflictException("idempotency key was already used for a different request");
    }
    return existing;
  }

  // Gate 4 for orders: ownership is intrinsic to the order (server-set owner_sub), so access is an
  // identity check against the authenticated subject, not a SpiceDB relationship. A non-owner is
  // reported as not found so order ids cannot be enumerated by non-owners.
  private DecisionTrace requireOwner(CommercePrincipal principal, Order order, Permission permission) {
    SubjectRef subject = SubjectRef.user(principal.subject());
    ResourceRef resource = orderResource(order.id());
    if (!order.ownerSub().equals(principal.subject())) {
      throw new OrderNotFoundException("order not found: " + order.id().value());
    }
    return DecisionTrace.resource(true, subject, resource, permission, "owner_match");
  }

  // Bounded evidence for the history list: an owner-scoped read of the caller's own orders.
  private static DecisionTrace ownerScopedListTrace(CommercePrincipal principal) {
    return DecisionTrace.resource(
        true, SubjectRef.user(principal.subject()), new ResourceRef("order", "*"),
        ORDER_READ, "owner_scoped_list");
  }
}
